plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional shared signing key, so every CI build installs over the last one.
// CI decodes the KEYSTORE_BASE64 secret to a file and points CALLIFT_KEYSTORE at it.
// Without it, Gradle uses the machine's normal debug key.
val sharedKeystore = System.getenv("CALLIFT_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "app.callift"
    compileSdk = 35
    defaultConfig { applicationId = "app.callift.x"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    signingConfigs {
        if (sharedKeystore != null) {
            create("shared") {
                storeFile = sharedKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "calliftx"
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (sharedKeystore != null) signingConfig = signingConfigs.getByName("shared")
        }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.health.connect:connect-client:1.1.0-alpha10")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
}
