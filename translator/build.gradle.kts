plugins {
    id("com.android.library")
    `maven-publish`
    signing
    id("org.jetbrains.dokka")
}

group = rootProject.group
version = rootProject.version

android {
    namespace = "com.rinwave.media3.usershader.translator"
    compileSdk = 37
    // Also pins glslang, see src/main/cpp/CMakeLists.txt.
    ndkVersion = "28.2.13676358"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
    // The shader survey also runs with the translator.
    sourceSets["androidTest"].kotlin.srcDir("../src/survey/kotlin")
    sourceSets["androidTest"].assets.srcDir("../src/androidTest/assets")
}

kotlin {
    explicitApi()
}

dokka { moduleName.set("Media3 UserShader Translator") }

dependencies {
    api(project(":"))

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")

    androidTestImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

extra["pomName"] = "Media3 UserShader Translator"
extra["pomDescription"] = "Lets Media3 UserShader run desktop GLSL shaders that Android GPU drivers reject"
apply(from = "../gradle/publish.gradle.kts")
