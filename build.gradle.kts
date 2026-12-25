import java.math.BigInteger

buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") } }

plugins {
    id("com.android.library") version "9.5.3"
    `maven-publish`
    signing
}

group = "io.github.lindevhard"
version = "0.3.0"

abstract class PrepareLicenseFiles : DefaultTask() {
    @get:InputFiles abstract val notices: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun copyNotices() {
        val dir = output.dir("META-INF/media3-usershader").get().asFile
        dir.mkdirs()
        notices.forEach { it.copyTo(dir.resolve(it.name), overwrite = true) }
    }
}

androidComponents.onVariants { variant ->
    val prepare = tasks.register<PrepareLicenseFiles>("${variant.name}LicenseFiles") {
        notices.from("LICENSE", "NOTICE")
    }
    variant.sources.resources?.addGeneratedSourceDirectory(prepare, PrepareLicenseFiles::output)
}

tasks.withType<Jar>().configureEach {
    from(files("LICENSE", "NOTICE")) { into("META-INF/media3-usershader") }
}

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
    api("androidx.media3:media3-effect:1.11.2")
    api("androidx.media3:media3-common:1.11.2")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")

    androidTestImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
    androidTestImplementation("androidx.media3:media3-exoplayer:1.11.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

val release = publishing.publications.register<MavenPublication>("release") {
    afterEvaluate { from(components["release"]) }
    pom {
        name.set("Media3 UserShader")
        description.set("Multi-pass shaders for AndroidX Media3 and Android bitmaps with mpv/libplacebo format support")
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

// Central releases use the stable subset of SemVer. The "v" belongs to Git only.
val releaseVersion = version.toString()
val releaseTag = providers.gradleProperty("releaseTag")
val releaseNotes = layout.projectDirectory.file("CHANGELOG.md")
val verifyReleaseVersion by tasks.registering {
    group = "verification"
    description = "Verify the stable Maven version, changelog and optional Git tag."
    inputs.property("version", releaseVersion)
    inputs.property("tag", releaseTag.orElse(""))
    inputs.file(releaseNotes)
    doLast {
        val number = "(0|[1-9][0-9]*)"
        val stable = Regex("$number\\.$number\\.$number")
        check(stable.matches(releaseVersion)) { "Expected MAJOR.MINOR.PATCH, got $releaseVersion" }
        releaseTag.orNull?.let { tag ->
            check(tag == "v$releaseVersion") { "Expected v$releaseVersion, got $tag" }
        }
        val versions = releaseNotes.asFile.readLines()
            .filter { it.startsWith("## ") && it != "## Unreleased" }
            .map { it.removePrefix("## ") }
        check(versions.firstOrNull() == releaseVersion) { "First release heading must be ## $releaseVersion" }
        val numbers = versions.map { entry ->
            check(stable.matches(entry)) { "Invalid release heading: $entry" }
            entry.split('.').map { it.toBigInteger() }
        }
        val order = compareBy<List<BigInteger>>({ it[0] }, { it[1] }, { it[2] })
        check(numbers.zipWithNext().all { (newer, older) -> order.compare(newer, older) > 0 }) {
            "List each release once in descending version order"
        }
    }
}

tasks.named("check") { dependsOn(verifyReleaseVersion) }
tasks.named("centralBundle") { dependsOn(verifyReleaseVersion) }
