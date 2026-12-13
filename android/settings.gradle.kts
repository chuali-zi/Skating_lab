pluginManagement {
    repositories {
        google()
        // Optional in verification CI only; the mirror carries Maven Central artifacts.
        if (System.getenv("SKATING_CI_CENTRAL_MIRROR") == "1") {
            maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Optional in verification CI only; the mirror carries Maven Central artifacts.
        if (System.getenv("SKATING_CI_CENTRAL_MIRROR") == "1") {
            maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}
rootProject.name = "SkatingLab"
include(":app")
