plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional shared signing key, so every CI build installs over the last one.
// CI decodes the KEYSTORE_BASE64 secret to a file and points CALLIFT_KEYSTORE at it.
// Without it, Gradle uses the machine's normal debug key.
val sharedKeystore = System.getenv("CALLIFT_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }

// Each CI build gets a higher version number (the Actions run number), so Android treats it as an update.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "app.callift"
    compileSdk = 35
    defaultConfig { applicationId = "app.callift.x"; minSdk = 26; targetSdk = 35; versionCode = buildNumber; versionName = "1.0.$buildNumber" }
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
    packaging { resources { excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.android.gms:play-services-base:18.5.0")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // Claude API (AI meal photo recognition), official Anthropic SDK
    implementation("com.anthropic:anthropic-java:3.24.0")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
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
