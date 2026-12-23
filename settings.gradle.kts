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
        // PICO Spatial SDK artifacts are hosted on the Volcengine Maven repository
        // (same repository PICO documents for its platform SDKs).
        maven { url = uri("https://artifact.bytedance.com/repository/Volcengine/") }
    }
}
rootProject.name = "pico-spatial-ops"
include(":app")
