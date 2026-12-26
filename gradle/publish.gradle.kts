// Shared by both published artifacts. Set the extra properties pomName and pomDescription first.

val publishing = extensions.getByType<PublishingExtension>()
val release = publishing.publications.register<MavenPublication>("release") {
    afterEvaluate { from(components["release"]) }
    if (project != rootProject) artifactId = "${rootProject.name}-${project.name}"
    pom {
        name.set(project.extra["pomName"].toString())
        description.set(project.extra["pomDescription"].toString())
        url.set("https://github.com/LinDevHard/media3-usershader")
        licenses {
            license {
                name.set("Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("LinDevHard")
                name.set("LinDevHard")
            }
        }
        scm {
            url.set("https://github.com/LinDevHard/media3-usershader")
            connection.set("scm:git:https://github.com/LinDevHard/media3-usershader.git")
            developerConnection.set("scm:git:ssh://git@github.com/LinDevHard/media3-usershader.git")
        }
    }
}

publishing.repositories.maven {
    name = "staging"
    url = rootProject.layout.buildDirectory.dir("staging").get().asFile.toURI()
}

providers.environmentVariable("SIGNING_KEY").orNull?.let { key ->
    configure<SigningExtension> {
        useInMemoryPgpKeys(key, System.getenv("SIGNING_PASSWORD"))
        sign(release.get())
    }
}
