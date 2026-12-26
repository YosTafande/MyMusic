plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.mymusic"
    compileSdk = 35
    defaultConfig { applicationId = "com.example.mymusic"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    // The signing key is never stored in the repository. GitHub Actions supplies it from a secret,
    // so only the owner's builds can update an installed copy of the app.
    val key = System.getenv("SIGNING_KEYSTORE")?.let { file(it) }?.takeIf { it.isFile }
    signingConfigs {
        if (key != null) create("owner") {
            storeFile = key
            storeType = "PKCS12"
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "mymusic"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    // without the key, a build is signed with the machine's own throwaway debug key
    buildTypes {
        getByName("release") { signingConfig = signingConfigs.getByName(if (key != null) "owner" else "debug") }
    }
    lint { checkReleaseBuilds = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
}
