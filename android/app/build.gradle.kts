import mihon.buildlogic.Config
import mihon.buildlogic.getBuildTime
import mihon.buildlogic.getCommitCount
import mihon.buildlogic.getGitSha
import java.util.Properties

plugins {
    id("mihon.android.application")
    id("mihon.android.application.compose")
    id("com.github.zellius.shortcut-helper")
    kotlin("plugin.parcelize")
    kotlin("plugin.serialization")
    alias(libs.plugins.aboutLibraries)
    id("com.github.ben-manes.versions")
}

shortcutHelper.setFilePath("./shortcuts.xml")

val signingPropertiesFile = providers.gradleProperty("tsuzuki.signing")
    .orElse(providers.environmentVariable("TSUZUKI_SIGNING"))
    .orNull
    ?.let(rootProject::file)
val releaseSigningProperties = Properties().apply {
    if (signingPropertiesFile?.isFile == true) {
        signingPropertiesFile.inputStream().use { load(it) }
    }
}

// Tsuzuki's own app IDs at the trackers stay outside the repository, as the signing keys do. A tracker without one keeps
// Komikku's ID and callback. See docs/engine/TRACKER-IDS.md.
val trackersFile = providers.environmentVariable("TSUZUKI_TRACKERS")
    .orElse(providers.environmentVariable("LOCALAPPDATA").map { "$it/Tsuzuki/trackers.properties" })
    .orNull
    ?.let(rootProject::file)
val trackerApps = Properties().apply {
    if (trackersFile?.isFile == true) trackersFile.inputStream().use { load(it) }
}
fun trackerApp(key: String): String = trackerApps.getProperty(key).orEmpty().trim().also {
    // Never name the value: build output gets shared.
    require(it.matches(Regex("[A-Za-z0-9._~-]*"))) { "trackers.properties: \"$key\" holds a character that no app ID or secret has" }
}
val ownTrackers = mapOf(
    "anilist" to listOf("id"),
    "myanimelist" to listOf("id"),
    "shikimori" to listOf("id", "secret"),
    "bangumi" to listOf("id", "secret"),
    "mangabaka" to listOf("id"),
).filter { (tracker, needs) ->
    val missing = needs.filter { trackerApp("$tracker.$it").isEmpty() }
    if (missing.size in 1 until needs.size) logger.warn("trackers.properties: $tracker has no ${missing.single()}, so it keeps Komikku's app ID")
    missing.isEmpty()
}.keys
// Another build beside the release build would catch its callbacks: the sites know only one address.
val testTrackerLogin = providers.gradleProperty("tsuzuki.trackerLogin").orNull.toBoolean()

android {
    namespace = "eu.kanade.tachiyomi"

    // Only to compile against the memory warning of Android 17 QPR2. The target stays where it is.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.errnolink.tsuzuki"

        versionCode = 69
        versionName = "0.4.0"

        buildConfigField("String", "COMMIT_COUNT", "\"${getCommitCount()}\"")
        buildConfigField("String", "COMMIT_SHA", "\"${getGitSha()}\"")
        buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLastCommitTime = false)}\"")
        buildConfigField("boolean", "PERF_TRACING", "false")

        listOf("anilist.id", "myanimelist.id", "shikimori.id", "shikimori.secret", "bangumi.id", "bangumi.secret", "mangabaka.id").forEach { key ->
            val value = if (key.substringBefore('.') in ownTrackers) trackerApp(key) else ""
            buildConfigField("String", "TRACKER_" + key.replace('.', '_').uppercase(), "\"$value\"")
        }
        listOf("anilist", "myanimelist", "shikimori", "bangumi").forEach { tracker ->
            val own = tracker in ownTrackers
            manifestPlaceholders["${tracker}Scheme"] = if (own) "tsuzuki" else "komikku"
            manifestPlaceholders["${tracker}OtherScheme"] = if (own) "tsuzuki" else "mihon"
        }
        buildConfigField("boolean", "TRACKER_LOGIN", "$testTrackerLogin")
        manifestPlaceholders["trackerLogin"] = "$testTrackerLogin"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The sync probe path logs via android.util.Log (logcat); stub it in JVM tests.
    testOptions {
        unitTests.isReturnDefaultValues = true
        // The polish renders and the style switch test run the real activity under Robolectric.
        unitTests.isIncludeAndroidResources = true
    }

    val releaseSigning = if (signingPropertiesFile?.isFile == true) {
        signingConfigs.create("tsuzukiRelease") {
            storeFile = signingPropertiesFile.parentFile.resolve(releaseSigningProperties.getProperty("storeFile"))
            storePassword = releaseSigningProperties.getProperty("storePassword")
            keyAlias = releaseSigningProperties.getProperty("keyAlias")
            keyPassword = releaseSigningProperties.getProperty("keyPassword")
        }
    } else {
        null
    }

    buildTypes {
        val debug by getting {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-${getCommitCount()}"
            isPseudoLocalesEnabled = true
            buildConfigField("boolean", "PERF_TRACING", "true")
        }
        val release by getting {
            signingConfig = releaseSigning
            isMinifyEnabled = Config.enableCodeShrink
            isShrinkResources = Config.enableCodeShrink

            proguardFiles("proguard-android-optimize.txt", "proguard-rules.pro")

            buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLastCommitTime = true)}\"")
        }

        val commonMatchingFallbacks = listOf(release.name)

        create("releaseTest") {
            initWith(release)

            applicationIdSuffix = ".rt"
            isMinifyEnabled = false
            isShrinkResources = false

            matchingFallbacks.addAll(commonMatchingFallbacks)
        }
        create("foss") {
            initWith(release)

            applicationIdSuffix = ".foss"

            matchingFallbacks.addAll(commonMatchingFallbacks)
        }
        create("preview") {
            initWith(release)

            applicationIdSuffix = ".beta"
            isProfileable = true

            versionNameSuffix = debug.versionNameSuffix
            signingConfig = debug.signingConfig

            matchingFallbacks.addAll(commonMatchingFallbacks)

            buildConfigField("String", "BUILD_TIME", "\"${getBuildTime(useLastCommitTime = false)}\"")
        }
        create("benchmark") {
            initWith(release)

            isDebuggable = false
            isProfileable = true
            versionNameSuffix = "${debug.versionNameSuffix}-benchmark"
            applicationIdSuffix = ".benchmark"

            signingConfig = debug.signingConfig

            buildConfigField("boolean", "PERF_TRACING", "true")

            matchingFallbacks.addAll(commonMatchingFallbacks)
        }
        // Last, because the builds above start as a copy of release.
        release.buildConfigField("boolean", "TRACKER_LOGIN", "true")
        release.manifestPlaceholders["trackerLogin"] = "true"
    }

    sourceSets {
        getByName("preview").res.srcDirs("src/beta/res")
        getByName("benchmark").res.srcDirs("src/debug/res")
    }

    splits {
        abi {
            isEnable = true
            isUniversalApk = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    packaging {
        // From a minimum of 28 on the default stores the code uncompressed: a debug APK of 88 MB becomes 178 MB to download.
        dex.useLegacyPackaging = true
        jniLibs {
            keepDebugSymbols += listOf(
                "libandroidx.graphics.path",
                "libarchive-jni",
                "libconscrypt_jni",
                "libimagedecoder",
                "libquickjs",
                "libsqlite3x",
            )
                .map { "**/$it.so" }
        }
        resources {
            excludes += setOf(
                "kotlin-tooling-metadata.json",
                "LICENSE.txt",
                "META-INF/**/*.properties",
                "META-INF/**/LICENSE.txt",
                "META-INF/*.properties",
                "META-INF/*.version",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/NOTICE",
                "META-INF/README.md",
            )
        }
    }

    dependenciesInfo {
        includeInApk = Config.includeDependencyInfo
        includeInBundle = Config.includeDependencyInfo
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true

        // Disable some unused things
        renderScript = false
        shaders = false
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi",
            "-opt-in=androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
            "-opt-in=coil3.annotation.ExperimentalCoilApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
            "-opt-in=kotlinx.coroutines.InternalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
            "-Xannotation-default-target=param-property",
        )
    }
}

dependencies {
    implementation(projects.i18n)
    // KMK -->
    implementation(projects.i18nKmk)
    // KMK <--
    // SY -->
    implementation(projects.i18nSy)
    // SY <--
    implementation(projects.core.archive)
    implementation(projects.core.common)
    implementation(projects.coreMetadata)
    implementation(projects.sourceApi)
    implementation(projects.sourceLocal)
    implementation(projects.data)
    implementation(projects.domain)
    implementation(projects.designsystem)
    implementation(projects.presentationCore)
    implementation(projects.presentationWidget)

    // Compose
    implementation(compose.activity)
    implementation(compose.foundation)
    implementation(compose.material3.core)
    implementation(compose.material.icons)
    implementation(compose.animation)
    implementation(compose.animation.graphics)
    debugImplementation(compose.ui.tooling)
    implementation(compose.ui.tooling.preview)
    implementation(compose.ui.util)

    implementation(androidx.interpolator)

    implementation(androidx.paging.runtime)
    implementation(androidx.paging.compose)

    implementation(libs.bundles.sqlite)
    // SY -->
    implementation(sylibs.sqlcipher)
    // SY <--

    implementation(kotlinx.reflect)
    implementation(kotlinx.immutables)

    implementation(platform(kotlinx.coroutines.bom))
    implementation(kotlinx.bundles.coroutines)

    // AndroidX libraries
    implementation(androidx.annotation)
    implementation(androidx.appcompat)
    implementation(androidx.biometricktx)
    implementation(androidx.constraintlayout)
    implementation(androidx.corektx)
    implementation(androidx.splashscreen)
    implementation(androidx.window)
    implementation(androidx.recyclerview)
    implementation(androidx.profileinstaller)

    implementation(androidx.bundles.lifecycle)

    // Job scheduling
    implementation(androidx.workmanager)

    // RxJava
    implementation(libs.rxjava)

    // Networking
    implementation(libs.bundles.okhttp)
    implementation(libs.okio)
    implementation(libs.conscrypt.android) // TLS 1.3 support for Android < 10

    // Data serialization (JSON, protobuf, xml)
    implementation(kotlinx.bundles.serialization)

    // HTML parser
    implementation(libs.jsoup)

    // Disk
    implementation(libs.disklrucache)
    implementation(libs.unifile)

    // Preferences
    implementation(libs.preferencektx)

    // Dependency injection
    implementation(libs.injekt)

    // Image loading
    implementation(platform(libs.coil.bom))
    implementation(libs.bundles.coil)
    implementation(libs.telephoto.zoomable)
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.image.decoder)

    // UI libraries
    implementation(libs.material)
    implementation(libs.richeditor.compose)
    implementation(libs.aboutLibraries.compose)
    implementation(libs.bundles.voyager)
    implementation(libs.swipe)
    implementation(libs.compose.webview)
    implementation(libs.compose.grid)
    implementation(libs.reorderable)
    implementation(libs.bundles.markdown)

    // KMK -->
    implementation(libs.palette.ktx)
    implementation(libs.haze)
    implementation(projects.flagkit)
    // KMK <--

    // Logging
    implementation(libs.timber)
    implementation(libs.logcat)

    // Shizuku
    implementation(libs.bundles.shizuku)

    // String similarity
    implementation(libs.stringSimilarity)

    // Tests
    testImplementation(libs.bundles.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.robolectric)
    testImplementation(compose.glance)
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage.engine)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)

    // For detecting memory leaks; see https://square.github.io/leakcanary/
    // debugImplementation(libs.leakcanary.android)
    implementation(libs.leakcanary.plumber)

    testImplementation(kotlinx.coroutines.test)

    // SY -->
    // Better logging (EH)
    implementation(sylibs.xlog)

    // Google drive
    implementation(sylibs.google.api.services.drive)

    // ZXing Android Embedded
    implementation(sylibs.zxing.android.embedded)
}

androidComponents {
    onVariants(selector().withFlavor("default" to "standard")) {
        // Only excluding in standard flavor because this breaks
        // Layout Inspector's Compose tree
        it.packaging.resources.excludes.add("META-INF/*.version")
    }
}

buildscript {
    dependencies {
        classpath(kotlinx.gradle)
    }
}
val verifyDevInstall = tasks.register("verifyDevInstall") {
    group = "install"
    description = "Pre-runs the platform verifier for the dev build on the dev emulator."
    val adb = androidComponents.sdkComponents.adb
    val devApplicationId = requireNotNull(android.defaultConfig.applicationId) +
        android.buildTypes.getByName("debug").applicationIdSuffix.orEmpty()
    val devSerial = "emulator-5554"
    doLast {
        val adbPath = adb.get().asFile.absolutePath
        val emulatorOnline = ProcessBuilder(adbPath, "devices").start()
            .inputStream.bufferedReader().readLines()
            .drop(1)
            .any { it == "$devSerial\tdevice" }
        if (!emulatorOnline) return@doLast
        logger.lifecycle("verifyDevInstall: compiling $devApplicationId on $devSerial")
        ProcessBuilder(
            adbPath, "-s", devSerial, "shell", "cmd", "package", "compile",
            "-m", "verify", "-f", devApplicationId,
        ).inheritIO().start().waitFor()
    }
}
tasks.matching { it.name == "installDebug" }.configureEach { finalizedBy(verifyDevInstall) }

// Every screen to PNG: ./gradlew :app:testDebugUnitTest -Ppolish.render=<folder under docs/polish/renders>
// Other window sizes: -Ppolish.sizes=landscape,tablet. Another place: -Ppolish.out=<folder>.
tasks.withType<Test>().configureEach {
    val renderFolder = providers.gradleProperty("polish.render").orNull
    // All app tests share one process; with 1.5 GB it ran out before the last classes.
    maxHeapSize = if (renderFolder != null) "2g" else "3g"
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    if (renderFolder != null) {
        systemProperty("polish.render", renderFolder)
        val out = rootProject.file(providers.gradleProperty("polish.out").orNull ?: "docs/polish/renders/$renderFolder")
        systemProperty("polish.out", out.absolutePath)
        providers.gradleProperty("polish.sizes").orNull?.let { systemProperty("polish.sizes", it) }
        providers.gradleProperty("polish.only").orNull?.let { systemProperty("polish.only", it) }
        providers.gradleProperty("polish.looks").orNull?.let { systemProperty("polish.looks", it) }
        val tables = layout.buildDirectory.dir("polish/$renderFolder").get().asFile
        systemProperty("polish.tables", tables.absolutePath)
        // Only the render classes, one JVM each: the app's dependency graph is a process-wide singleton.
        include("dev/errnolink/tsuzuki/polish/Render*")
        maxParallelForks = 3
        setForkEvery(1)
        outputs.upToDateWhen { false }
        doFirst { tables.deleteRecursively() }
        doLast {
            val rows = tables.listFiles().orEmpty().sorted().flatMap { it.readLines() }.filter(String::isNotBlank)
            if (rows.isNotEmpty()) out.resolve("measurements.tsv").apply { parentFile.mkdirs() }.writeText(
                "screen\tlook\tkind\tcovers%\treading%\tcontrols%\theaders+padding%\tcover w dp\tcover h dp\ttitles\n" + rows.joinToString("\n", postfix = "\n"),
            )
        }
    }
}
