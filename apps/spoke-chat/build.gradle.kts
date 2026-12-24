plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.bindx.chat"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.bindx.chat"
        minSdk = 26
        targetSdk = 36
        versionCode = 19
        versionName = "1.0.0"
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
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

    sourceSets {
        getByName("test") {
            // PdfBox-Android keeps glyph lists and the fallback font in assets.
            // JVM tests have no AssetManager, so those files are copied onto this classpath.
            resources.srcDir(project.layout.buildDirectory.dir("generated/pdfbox-test-resources"))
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
    implementation(libs.androidx.datastore.preferences)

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
    // BouncyCastle is an api dependency of PdfBox-Android and is not used for text extraction.
    implementation(libs.pdfbox.android) {
        exclude(group = "org.bouncycastle")
    }
    implementation(libs.jsoup)
    implementation(libs.readability4j) {
        exclude(group = "org.jetbrains.kotlin")
        exclude(group = "org.jsoup")
    }
    implementation(libs.quickjs4j)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

val pdfboxAar = configurations.create("pdfboxAar") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    add("pdfboxAar", libs.pdfbox.android)
}

val unpackPdfboxTestResources = tasks.register<Copy>("unpackPdfboxTestResources") {
    from(zipTree(pdfboxAar.singleFile)) {
        include(
            "assets/com/tom_roush/pdfbox/resources/glyphlist/**",
            "assets/com/tom_roush/pdfbox/resources/afm/**",
            "assets/com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf",
        )
        eachFile {
            val parts = relativePath.segments
            if (parts.firstOrNull() == "assets") {
                relativePath = org.gradle.api.file.RelativePath(true, *parts.drop(1).toTypedArray())
            }
        }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("generated/pdfbox-test-resources"))
}

tasks.matching { it.name.startsWith("process") && it.name.endsWith("UnitTestJavaRes") }.configureEach {
    dependsOn(unpackPdfboxTestResources)
}

// Local sideload key, when present. Not a Play upload key. The keystore directory is not in git.
val sideloadSigning = rootProject.file("keystore/debug-signing.gradle")
if (sideloadSigning.exists()) {
    apply(from = sideloadSigning)
}
apply(from = rootProject.file("gradle/release-signing.gradle"))
apply(from = rootProject.file("gradle/play-publishing.gradle"))
