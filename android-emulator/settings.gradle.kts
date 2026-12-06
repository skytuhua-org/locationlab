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
    }
}

rootProject.name = "locationlab-android-emulator"

include(
    ":domain",
    ":control-protocol",
    ":gpx-core",
    ":simulation-core",
    ":routing",
    ":emulator-bridge",
    ":host",
    ":verification",
)

val explicitAndroidSetting = providers.gradleProperty("includeAndroid").orNull
val localProperties = file("local.properties")
val localSdkDir = if (localProperties.isFile) {
    java.util.Properties().apply {
        localProperties.inputStream().use(::load)
    }.getProperty("sdk.dir")
} else {
    null
}

val androidDecision = when (explicitAndroidSetting) {
    "true" -> true to "Gradle property includeAndroid=true"
    "false" -> false to "Gradle property includeAndroid=false"
    null -> {
        val configuredSdk = sequenceOf(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
            localSdkDir,
        ).firstOrNull { !it.isNullOrBlank() }
        (configuredSdk != null) to if (configuredSdk != null) {
            "an Android SDK path is configured"
        } else {
            "no Android SDK path is configured"
        }
    }
    else -> throw GradleException("includeAndroid must be either true or false, but was '$explicitAndroidSetting'.")
}

if (androidDecision.first) {
    include(":controller-app", ":observer-app")
}

logger.lifecycle("Android modules included: ${androidDecision.first} (${androidDecision.second}).")
