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
rootProject.name = "Kav"
include(":app")
// Kav payments: the second app that reads Rav-Pass's tickets and brings the rider back to Kav (pay/).
include(":pay")
