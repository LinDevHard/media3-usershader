plugins { id("com.android.application") }

android {
    namespace = "com.rinwave.releasecheck"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    implementation(project(":old-client"))
    implementation(project(":old-client-0.4.1"))
    implementation("io.github.lindevhard:media3-usershader:${providers.gradleProperty("candidate").get()}")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
