plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Reversible: gradle.properties bindx.buildSd=true rebuilds Vulkan SD / KleidiAI native.
val bindxBuildSd = (findProperty("bindx.buildSd") as String?)?.toBoolean() ?: false

// libonnxruntime.so for CMake (bindx_stt links it) and packaging, extracted from the resolved AARs:
// arm64-v8a from onnxruntime-android-qnn (QNN EP), x86_64 (emulator) from the CPU onnxruntime-android
// of the same version, which the QNN AAR does not ship. On x86_64 that includes the Java API's JNI bridge
// (libonnxruntime4j_jni.so): without it every ONNX session (Piper TTS) fails on the emulator with
// UnsatisfiedLinkError. On arm64 the bridge comes with the QNN AAR itself.
val ortVersion = libs.versions.onnxruntime.get()
val ortJniDir = layout.buildDirectory.dir("ort-jni")
val ortAars = mapOf(
    "arm64-v8a" to ("com.microsoft.onnxruntime:onnxruntime-android-qnn:$ortVersion@aar" to listOf("libonnxruntime.so")),
    "x86_64" to ("com.microsoft.onnxruntime:onnxruntime-android:$ortVersion@aar" to listOf("libonnxruntime.so", "libonnxruntime4j_jni.so")),
)
val extractOnnxRuntime by tasks.registering(Sync::class) {
    description = "Extracts the ONNX Runtime $ortVersion native libraries per ABI from the AARs."
    ortAars.forEach { (abi, source) ->
        val (coordinates, libs) = source
        val aar = configurations.detachedConfiguration(dependencies.create(coordinates)).apply { isTransitive = false }
        libs.forEach { lib ->
            from({ zipTree(aar.singleFile) }) {
                include("jni/$abi/$lib")
                eachFile { path = "$abi/$lib" }
                includeEmptyDirs = false
            }
        }
    }
    into(ortJniDir)
}

android {
    namespace = "org.bindx.runtime"
    compileSdk = 35
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "org.bindx.runtime"
        minSdk = 27
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        buildConfigField("boolean", "BINDX_BUILD_SD", bindxBuildSd.toString())

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
                arguments += "-DGGML_OPENMP=OFF"
                arguments += "-DBINDX_BUILD_SD=${if (bindxBuildSd) "ON" else "OFF"}"
                arguments += "-DBINDX_ORT_JNI_DIR=${ortJniDir.get().asFile.invariantSeparatorsPath}"
            }
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(ortJniDir)
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // 16KB devices (S25): uncompressed JNI so AGP 8.5+ zip-aligns .so to 16KB.
    // Naive extract+compress made the system checker report "Unknown error"
    // even for ELF-aligned libs. NDK libomp.so is 4KB — never package it.
    packaging {
        jniLibs {
            keepDebugSymbols.add("**/libbindx_whisper.so")
            keepDebugSymbols.add("**/libbindx_stt.so")
            if (bindxBuildSd) {
                keepDebugSymbols.add("**/libbindx_sd.so")
            } else {
                // Stale cmake copies under jniLibs must not ship while SD native is paused.
                excludes += "**/libbindx_sd.so"
            }
            keepDebugSymbols.add("**/libQnnHtp*Skel.so")
            useLegacyPackaging = true
            excludes += "**/libomp.so"
            // Exclude legacy Hexagon HTP skels, keeping only V79 for SM8750 (Snapdragon 8 Elite) test device
            excludes += "**/libQnnHtpV68*.so"
            excludes += "**/libQnnHtpV69*.so"
            excludes += "**/libQnnHtpV73*.so"
            excludes += "**/libQnnHtpV75*.so"
            excludes += "**/libQnnHtpV81*.so"
            pickFirsts += "**/libQnn*.so"
            pickFirsts += "**/libc++_shared.so"
            pickFirsts += "**/libonnxruntime.so"
        }
    }
}

tasks.named("preBuild") { dependsOn(extractOnnxRuntime) }
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") || (it.name.startsWith("merge") && it.name.endsWith("JniLibFolders")) }
    .configureEach { dependsOn(extractOnnxRuntime) }

// The QNN build of ONNX Runtime replaces the CPU-only artifact that dependencies pull in transitively.
configurations.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    implementation(libs.bindx.spec)
    implementation(libs.bindx.client)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    // Room DB
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // SAF DocumentFile & Coroutines
    implementation(libs.androidx.documentfile)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // ONNX Runtime Android Engine, QNN build (CPU plus the QNN execution provider for EPContext graphs).
    // The QNN libraries come from jniLibs (QAIRT 2.50), not the AAR's qnn-runtime dependency.
    implementation(libs.onnxruntime.android) {
        exclude(group = "com.qualcomm.qti", module = "qnn-runtime")
    }

    // Runtime Submodules & Engines
    implementation(project(":bindx-common"))
    implementation(project(":engine-litert"))

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.org.json)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

// Local sideload key, when present. Not a Play upload key. The keystore directory is not in git.
val sideloadSigning = rootProject.file("keystore/debug-signing.gradle")
if (sideloadSigning.exists()) {
    apply(from = sideloadSigning)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}
