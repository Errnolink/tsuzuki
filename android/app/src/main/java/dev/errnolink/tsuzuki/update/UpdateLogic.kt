package dev.errnolink.tsuzuki.update

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object UpdateLogic {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    private val tagVersionCodeRegex = Regex("""^v?(\d+)-(.+)$""")
    private val tagNumericOnlyRegex = Regex("""^v?(\d+)$""")
    private val semverPrefixRegex = Regex("""^v?(\d+(?:\.\d+)*)""")

    private val releaseTagRegex = Regex("""^v\d""")
    private const val STABLE_APPLICATION_ID = "dev.errnolink.tsuzuki"

    fun parseRelease(jsonString: String): GithubRelease {
        return json.decodeFromString(GithubRelease.serializer(), jsonString)
    }

    fun parseReleases(jsonString: String): List<GithubRelease> {
        return json.decodeFromString(ListSerializer(GithubRelease.serializer()), jsonString)
    }

    fun latestAndroidRelease(releases: List<GithubRelease>): GithubRelease? = androidReleases(releases).firstOrNull()

    /** Published releases of the app, the newest first. */
    private fun androidReleases(releases: List<GithubRelease>): List<GithubRelease> {
        return releases
            .filter { !it.draft && !it.prerelease && releaseTagRegex.containsMatchIn(it.tagName) }
            .sortedWith { a, b -> compareSemver(b.tagName, a.tagName) }
    }

    /**
     * The newest release this phone can install, when it is newer than the app. [learnedSdks] holds what the APK
     * behind a download address turned out to need, for releases whose notes do not say it.
     */
    fun decide(
        releases: List<GithubRelease>,
        applicationId: String,
        supportedAbis: Array<String>,
        currentVersionCode: Long,
        currentVersionName: String,
        deviceSdk: Int,
        learnedSdks: Map<String, Int> = emptyMap(),
    ): CheckResult {
        var refused: CheckResult? = null
        for (release in androidReleases(releases)) {
            val candidate = findReleaseCandidate(
                release = release,
                applicationId = applicationId,
                supportedAbis = supportedAbis,
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName,
            ) ?: break
            val sdk = AndroidRequirement.fromNotes(release.body) ?: learnedSdks[candidate.downloadUrl]
            if (sdk == null || sdk <= deviceSdk) return CheckResult.NewUpdate(candidate)
            if (refused == null) refused = CheckResult.NeedsNewerAndroid(candidate.versionName, sdk)
        }
        return refused ?: CheckResult.NoNewUpdate
    }

    fun extractVersionCode(tagName: String, assetVersionCode: Long? = null): Long? {
        if (assetVersionCode != null && assetVersionCode > 0L) {
            return assetVersionCode
        }
        val matchComposite = tagVersionCodeRegex.matchEntire(tagName)
        if (matchComposite != null) {
            return matchComposite.groupValues[1].toLongOrNull()
        }
        val matchNumeric = tagNumericOnlyRegex.matchEntire(tagName)
        if (matchNumeric != null) {
            return matchNumeric.groupValues[1].toLongOrNull()
        }
        return null
    }

    fun extractVersionName(tagName: String): String {
        val matchComposite = tagVersionCodeRegex.matchEntire(tagName)
        if (matchComposite != null) {
            return matchComposite.groupValues[2]
        }
        return tagName.removePrefix("v")
    }

    fun isNewerVersion(
        remoteTag: String,
        remoteAssetVersionCode: Long? = null,
        currentVersionCode: Long,
        currentVersionName: String,
    ): Boolean {
        val remoteVersionCode = extractVersionCode(remoteTag, remoteAssetVersionCode)
        if (remoteVersionCode != null) {
            return remoteVersionCode > currentVersionCode
        }
        return compareSemver(remoteTag, currentVersionName) > 0
    }

    fun compareSemver(remoteTag: String, currentVersionName: String): Int {
        val remoteParts = parseSemverParts(remoteTag)
        val currentParts = parseSemverParts(currentVersionName)
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0L }
            val c = currentParts.getOrElse(i) { 0L }
            if (r != c) {
                return r.compareTo(c)
            }
        }
        return 0
    }

    private fun parseSemverParts(version: String): List<Long> {
        val match = semverPrefixRegex.find(version) ?: return emptyList()
        val digitsOnly = match.groupValues[1]
        return digitsOnly.split('.').mapNotNull { it.toLongOrNull() }
    }

    fun selectAsset(
        assets: List<GithubAsset>,
        applicationId: String,
        supportedAbis: Array<String>,
    ): GithubAsset? {
        if (!applicationId.startsWith(STABLE_APPLICATION_ID)) return null
        val channel = applicationId.removePrefix(STABLE_APPLICATION_ID).removePrefix(".")
        val prefix = if (channel.isEmpty()) "tsuzuki-" else "tsuzuki-$channel-"
        val wanted = supportedAbis.map { "$prefix$it.apk" } + "${prefix}universal.apk"
        return wanted.firstNotNullOfOrNull { name -> assets.firstOrNull { it.name.equals(name, ignoreCase = true) } }
    }

    fun evaluateInstallStatus(status: Int): InstallDecision {
        return when (status) {
            0 -> InstallDecision.Success
            -1 -> InstallDecision.PromptUser
            3 -> InstallDecision.Aborted
            else -> InstallDecision.FallbackPrompt
        }
    }

    internal fun releaseAsset(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host == "github.com" && parsed.port == 443 &&
            parsed.username.isEmpty() && parsed.password.isEmpty() &&
            (parsed.encodedPath.startsWith("/Errnolink/tsuzuki/releases/download/", ignoreCase = true) ||
                parsed.encodedPath.startsWith("/Errnolink/tsuzuki-android/releases/download/", ignoreCase = true))
    }

    fun findReleaseCandidate(
        release: GithubRelease,
        applicationId: String,
        supportedAbis: Array<String>,
        currentVersionCode: Long,
        currentVersionName: String,
    ): ReleaseCandidate? {
        val asset = selectAsset(release.assets, applicationId, supportedAbis) ?: return null
        if (!releaseAsset(asset.downloadUrl)) return null
        val assetVc = asset.versionCode ?: asset.altVersionCode
        val tag = release.tagName
        val isNewer = isNewerVersion(
            remoteTag = tag,
            remoteAssetVersionCode = assetVc,
            currentVersionCode = currentVersionCode,
            currentVersionName = currentVersionName,
        )
        if (!isNewer) return null
        val targetVersionCode = extractVersionCode(tag, assetVc)
            ?: (currentVersionCode + 1L)
        val targetVersionName = extractVersionName(tag)
        return ReleaseCandidate(
            versionCode = targetVersionCode,
            versionName = targetVersionName,
            downloadUrl = asset.downloadUrl,
            releaseUrl = release.htmlUrl,
            releaseNotes = release.body.orEmpty(),
            assetName = asset.name,
        )
    }
}
