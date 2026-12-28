pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
rootProject.name = "release-check"
include(":old-client", ":old-client-0.4.1", ":new-client", ":runner", ":translator-client")
