buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") } }

plugins {
    id("com.android.library") version "9.5.3"
    `maven-publish`
    signing
}

group = "io.github.lindevhard"
version = "0.1.0"

android {
    compileSdk = 37
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
    namespace = "com.rinwave.media3.usershader"
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // On-device GL tests reuse the JVM tests' third-party shader fixtures.
    sourceSets["androidTest"].assets.srcDir("src/test/resources")
    // The oracle case list's parser: the device test runs the cases, the JVM
    // test checks the list against the fixtures.
    sourceSets["test"].kotlin.srcDir("src/sharedTest/kotlin")
    sourceSets["androidTest"].kotlin.srcDir("src/sharedTest/kotlin")
}

kotlin {
    explicitApi()
}

dependencies {
    api("androidx.media3:media3-effect:1.11.1")
    api("androidx.media3:media3-common:1.11.1")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")

    androidTestImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

val release = publishing.publications.register<MavenPublication>("release") {
    afterEvaluate { from(components["release"]) }
    pom {
        name.set("Media3 UserShader")
        description.set("Multi-pass mpv user shaders for AndroidX Media3 and Android bitmaps")
        url.set("https://github.com/LinDevHard/media3-usershader")
        licenses {
            license {
                name.set("GNU General Public License v3.0")
                url.set("https://www.gnu.org/licenses/gpl-3.0.html")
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
    url = layout.buildDirectory.dir("staging").get().asFile.toURI()
}

providers.environmentVariable("SIGNING_KEY").orNull?.let { key ->
    signing {
        useInMemoryPgpKeys(key, System.getenv("SIGNING_PASSWORD"))
        sign(release.get())
    }
}

tasks.register<Zip>("centralBundle") {
    dependsOn("publishReleasePublicationToStagingRepository")
    from(layout.buildDirectory.dir("staging")) {
        include("io/github/lindevhard/${project.name}/${project.version}/**")
    }
    destinationDirectory.set(layout.buildDirectory)
    archiveFileName.set("central.zip")
    doFirst {
        check(!System.getenv("SIGNING_KEY").isNullOrBlank()) { "Central requires SIGNING_KEY" }
    }
}
