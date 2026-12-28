plugins {
    id("com.android.library")
    `maven-publish`
    signing
    id("org.jetbrains.dokka")
}

group = rootProject.group
version = rootProject.version

android {
    namespace = "com.rinwave.media3.usershader.exoplayer"
    compileSdk = 37
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
    sourceSets["androidTest"].assets.srcDir("../src/androidTest/assets")
}

kotlin {
    explicitApi()
}

dokka { moduleName.set("Media3 UserShader ExoPlayer") }

dependencies {
    api(project(":"))
    api("androidx.media3:media3-exoplayer:1.11.2")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")

    androidTestImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

extra["pomName"] = "Media3 UserShader ExoPlayer"
extra["pomDescription"] =
    "Tells the adaptive effect of Media3 UserShader about lost frames, playback speed and frame rate in ExoPlayer"
apply(from = "../gradle/publish.gradle.kts")
