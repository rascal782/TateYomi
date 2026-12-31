plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "jp.muse.tateyomi"
    compileSdk = 35
    defaultConfig {
        applicationId = "jp.muse.tateyomi"
        minSdk = 26
        targetSdk = 35
        versionCode = 110
        versionName = "0.61.3"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = false }
}
dependencies {
    // No AndroidX dependencies: the app uses only the Android framework + Kotlin stdlib,
    // which keeps builds light (and allows a manual aapt2/kotlinc/d8 build).
    testImplementation("junit:junit:4.13.2")
}
