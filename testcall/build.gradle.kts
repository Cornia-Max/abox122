// A small calling app on the real WebRTC library, the one most calling apps are built on. It knows nothing about
// Undertone. LinkTest makes it voice-ready and checks what it then hears from "its" microphone.
plugins { id("com.android.application") }
android {
    namespace = "app.undertone.testcall"; compileSdk = 36
    defaultConfig { applicationId = "app.undertone.testcall"; minSdk = 26; targetSdk = 36; versionCode = 1; versionName = "1"; ndk { abiFilters += listOf("x86_64", "arm64-v8a") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies { implementation("io.github.webrtc-sdk:android:150.7871.10") }
