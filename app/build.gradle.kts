plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.xo"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "app.xo.client"
        minSdk = 24
        targetSdk = 35
        versionCode = 23
        versionName = "0.5.7"
        // phones only: the Xray and WireGuard native libraries are ~35 MB per ABI
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Release signing: set XO_KEYSTORE (path), XO_KEYSTORE_PASSWORD, XO_KEY_ALIAS
    // and XO_KEY_PASSWORD. Without them the release APK is signed with the
    // debug key (fine for testing, but updates need one stable key).
    val ks = System.getenv("XO_KEYSTORE")
    signingConfigs {
        if (ks != null && file(ks).exists()) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("XO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("XO_KEY_ALIAS")
                keyPassword = System.getenv("XO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    // 0.5.0 / Windows 0.2.1: QR codes for sharing configs and subs
    implementation("com.google.zxing:core:3.5.3")
    // Xray-core for the VPN tab: 2dust/AndroidLibXrayLite v26.12.2 (libv2ray.aar, ~62 MB, not in git).
    // Fetch it with: bash scripts/get-libv2ray.sh  (CI does the same before building)
    implementation(files("libs/libv2ray.aar"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
