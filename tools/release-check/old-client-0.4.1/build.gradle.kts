plugins { id("com.android.library") }

// Compiled against 0.4.1 whatever the baseline is. :runner supplies the candidate.
android {
    namespace = "com.rinwave.releasecheck.oldclient041"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    sourceSets["main"].kotlin.directories.add("../client-0.4.1")
}

dependencies {
    compileOnly("io.github.lindevhard:media3-usershader:0.4.1")
}
