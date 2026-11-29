pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "BetterJet"
include(":shared")

// Keep pure Kotlin/iOS builds independent of a locally installed Android SDK.
val androidEnabled = providers.gradleProperty("enableAndroid").orNull?.toBooleanStrictOrNull()
    ?: (System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
        file("local.properties").exists())
if (androidEnabled) include(":androidApp")
