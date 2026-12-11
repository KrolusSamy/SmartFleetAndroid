plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val hereApiKey = providers.gradleProperty("HERE_API_KEY")
    .orElse(providers.environmentVariable("HERE_API_KEY"))
    .getOrElse("")
val escapedHereApiKey = hereApiKey.replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.smartfleet.driver"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.smartfleet.driver"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "HERE_API_KEY", "\"$escapedHereApiKey\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
