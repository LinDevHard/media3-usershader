plugins { id("com.android.library") }

// The same source against the staged AAR. Its Media3 classes come only from the published POM.
android {
    namespace = "com.rinwave.releasecheck.newclient"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    sourceSets["main"].kotlin.directories.add("../client")
}

dependencies {
    implementation("io.github.lindevhard:media3-usershader:${providers.gradleProperty("candidate").get()}")
}
