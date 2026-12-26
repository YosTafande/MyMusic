plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.mymusic"
    compileSdk = 35
    defaultConfig { applicationId = "com.example.mymusic"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    // the same key on every build, so new versions install over the old one
    signingConfigs {
        getByName("debug") {
            storeFile = file("mymusic.p12")
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "mymusic"
            keyPassword = "android"
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
}
