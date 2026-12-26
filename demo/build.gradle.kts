plugins {
    id("com.android.application")
}

android {
    namespace = "com.rinwave.usershader.demo"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.rinwave.usershader.demo"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = rootProject.version.toString()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":"))
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
}
