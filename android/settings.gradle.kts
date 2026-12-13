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
        maven("https://jitpack.io")
    }
}

rootProject.name = "ESP322Android"
include(":app")
include(":core:protocol")
include(":core:usb")
include(":core:terminal")
include(":core:bridge")
include(":core:tunnel")
