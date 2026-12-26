plugins { id("com.android.application") }

// A minified app that only adds the translator dependency. R8 must keep the service and its native methods.
android {
    namespace = "com.rinwave.releasecheck.translator"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    implementation("io.github.lindevhard:media3-usershader-translator:${providers.gradleProperty("candidate").get()}")
}
