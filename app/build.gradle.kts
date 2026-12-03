plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.myhub"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.myhub"
        minSdk = 26
        targetSdk = 35
        // CI sets GITHUB_RUN_NUMBER so every GitHub build is a newer version (Obtainium needs that).
        // Release builds (Vercel sandbox: MYHUB_BUILD, GitHub: GITHUB_RUN_NUMBER) get increasing versions.
        val run = (System.getenv("MYHUB_BUILD") ?: System.getenv("GITHUB_RUN_NUMBER"))?.toIntOrNull()
        versionCode = 100 + (run ?: 0)
        // "1.<versionCode>": always 3 digits after the dot, so Obtainium sorts it right as text or as numbers
        versionName = if (run != null) "1.${100 + run}" else "1.0-local"
    }

    signingConfigs {
        // Same key as Android Studio on the PC, so GitHub builds update the installed app in place.
        // CI decodes the MYHUB_KEYSTORE_B64 secret into this file; locally the normal debug key is used.
        getByName("debug") {
            System.getenv("MYHUB_KEYSTORE")?.let { path ->
                storeFile = file(path)
                storePassword = System.getenv("MYHUB_KEY_PASSWORD") ?: "android"
                keyAlias = System.getenv("MYHUB_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("MYHUB_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signs release with the debug key so you can sideload it straight away.
            // Swap for your own keystore if you ever distribute it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.navigation.compose)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.androidx.browser)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.okhttp.logging)
}
