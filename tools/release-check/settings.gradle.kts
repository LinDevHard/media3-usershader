pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
rootProject.name = "release-check"
include(":old-client", ":new-client", ":runner", ":translator-client")
