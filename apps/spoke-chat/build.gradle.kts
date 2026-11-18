plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.bindx.chat"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.bindx.chat"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    // Endive's jars each ship the same THIRD-PARTY.txt. The license is in THIRD_PARTY_NOTICES.md.
    packaging {
        resources {
            excludes += "THIRD-PARTY.txt"
        }
    }
}

dependencies {

    implementation(libs.bindx.client)
    implementation(project(":bindx-common"))
    implementation(project(":audio-duplex"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.documentfile)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.evalex)
    implementation(libs.mammoth)
    implementation(libs.quickjs4j)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

// Local sideload key, when present. Not a Play upload key. The keystore directory is not in git.
val sideloadSigning = rootProject.file("keystore/debug-signing.gradle")
if (sideloadSigning.exists()) {
    apply(from = sideloadSigning)
}
