plugins { id("com.android.library") }

// The same sources against the staged AAR. Its Media3 classes come only from the published POM.
android {
    namespace = "com.rinwave.releasecheck.newclient"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    sourceSets["main"].kotlin.directories.addAll(listOf("../client", "../client-0.4.1"))
}

dependencies {
    implementation("io.github.lindevhard:media3-usershader:${providers.gradleProperty("candidate").get()}")
}
