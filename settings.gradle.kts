pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipeExtractor is published via JitPack.
        maven("https://jitpack.io")
    }
}

rootProject.name = "ZotifyMusic"
include(":shared")
include(":sharedUi")
include(":desktopUi")
include(":desktopApp")

// The Android module only when there is an SDK to build it against. A machine
// set up for the desktop alone has none, and including it there fails at
// configuration time — before the desktop module it has nothing to do with can
// build at all.
// Read as a Properties file, not line by line: Android Studio writes the path
// escaped (`C\:\Users\...` on Windows), and only Properties undoes that.
val localAndroidSdk: String? = file("local.properties")
    .takeIf { it.isFile }
    ?.let { f -> java.util.Properties().apply { f.inputStream().use(::load) } }
    ?.getProperty("sdk.dir")
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

val androidSdkCandidates = listOfNotNull(
    localAndroidSdk,
    System.getenv("ANDROID_HOME")?.trim()?.takeIf { it.isNotEmpty() },
    System.getenv("ANDROID_SDK_ROOT")?.trim()?.takeIf { it.isNotEmpty() },
)
val androidSdk = androidSdkCandidates.firstOrNull { sdkPath ->
    val sdkDirectory = file(sdkPath)
    sdkDirectory.isDirectory &&
        sdkDirectory.resolve("platform-tools").isDirectory &&
        sdkDirectory.resolve("platforms").isDirectory
}

if (androidSdk != null) {
    include(":app")
    include(":tv")
    include(":wearos")
} else {
    logger.lifecycle("No Android SDK found — building the desktop targets only.")
}
