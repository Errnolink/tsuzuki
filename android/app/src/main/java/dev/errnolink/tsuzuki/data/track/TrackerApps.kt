package dev.errnolink.tsuzuki.data.track

import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiApi
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBakaApi
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeListApi
import eu.kanade.tachiyomi.data.track.shikimori.ShikimoriApi

/** An app as a tracker's site knows it. [callback] is the address the site sends the reader back to. */
class TrackerClient(val id: String, val secret: String = "", val callback: String = "", val own: Boolean = false) {
    val userAgent: String get() = "${if (own) "Tsuzuki" else "Komikku"} v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    // No id and no secret, so that neither can reach a log by accident.
    override fun toString() = "TrackerClient(own=$own)"
}

/** What a site gave the app after a sign-in. [clientId] tells which app it gave it to; older logins do not say. */
interface TrackerToken {
    val clientId: String?
    val refreshToken: String?
}

/** The apps this build knows for one tracker: Tsuzuki's when the build has its ID, and always Komikku's. */
class TrackerApp(private val komikku: TrackerClient, private val own: TrackerClient?, private val needsSecret: Boolean) {
    /** Every new sign-in uses this one. */
    val signIn: TrackerClient get() = own ?: komikku

    /** Only the app that got a login can renew it. Null: this build does not have that app's secret. */
    fun issuerOf(token: TrackerToken): TrackerClient? = when (val id = token.clientId) {
        // Logins from before Tsuzuki had its own IDs
        null, komikku.id -> komikku
        own?.id -> own
        else -> if (needsSecret) null else TrackerClient(id)
    }
}

class TrackerApps(
    aniListId: String = "",
    myAnimeListId: String = "",
    shikimoriId: String = "",
    shikimoriSecret: String = "",
    bangumiId: String = "",
    bangumiSecret: String = "",
    mangaBakaId: String = "",
) {
    val aniList = app("anilist-auth", TrackerClient(AnilistApi.CLIENT_ID), aniListId)
    val myAnimeList = app("myanimelist-auth", TrackerClient(MyAnimeListApi.CLIENT_ID), myAnimeListId)
    val shikimori = app(
        "shikimori-auth",
        TrackerClient(ShikimoriApi.CLIENT_ID, ShikimoriApi.CLIENT_SECRET, ShikimoriApi.REDIRECT_URL),
        shikimoriId,
        shikimoriSecret,
    )
    val bangumi = app(
        "bangumi-auth",
        TrackerClient(BangumiApi.CLIENT_ID, BangumiApi.CLIENT_SECRET, BangumiApi.REDIRECT_URL),
        bangumiId,
        bangumiSecret,
    )

    /** Null without our own ID: Komikku has none here, so the app does not know this tracker at all. */
    val mangaBaka = mangaBakaId.ifEmpty { null }
        ?.let { TrackerClient(it, callback = "tsuzuki://${MangaBakaApi.HOST}", own = true) }
        ?.let { TrackerApp(it, it, needsSecret = false) }

    private fun app(host: String, komikku: TrackerClient, id: String, secret: String? = null) = TrackerApp(
        komikku,
        own = TrackerClient(id, secret.orEmpty(), "tsuzuki://$host", own = true).takeIf { id.isNotEmpty() && secret?.isEmpty() != true },
        needsSecret = secret != null,
    )

    companion object {
        /** From trackers.properties, see docs/engine/TRACKER-IDS.md. */
        @Volatile
        var current = TrackerApps(
            BuildConfig.TRACKER_ANILIST_ID,
            BuildConfig.TRACKER_MYANIMELIST_ID,
            BuildConfig.TRACKER_SHIKIMORI_ID,
            BuildConfig.TRACKER_SHIKIMORI_SECRET,
            BuildConfig.TRACKER_BANGUMI_ID,
            BuildConfig.TRACKER_BANGUMI_SECRET,
            BuildConfig.TRACKER_MANGABAKA_ID,
        )
            internal set
    }
}
