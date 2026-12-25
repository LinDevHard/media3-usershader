plugins { id("com.android.library") }

// Compiled against the published release. The library itself is not passed on, so :runner supplies the candidate.
android {
    namespace = "com.rinwave.releasecheck.oldclient"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    sourceSets["main"].kotlin.directories.add("../client")
}

dependencies {
    compileOnly("io.github.lindevhard:media3-usershader:${providers.gradleProperty("baseline").get()}")
}
