plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// Same shared key and the same app ID as the phone app: the Wear OS Data Layer
// only connects a phone app and a watch app that share both.
val sharedKeystore = System.getenv("CALLIFT_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "app.callift.wear"
    compileSdk = 35
    defaultConfig { applicationId = "app.callift.x"; minSdk = 30; targetSdk = 34; versionCode = buildNumber; versionName = "1.0.$buildNumber" }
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
        getByName("debug") { if (sharedKeystore != null) signingConfig = signingConfigs.getByName("shared") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
}
