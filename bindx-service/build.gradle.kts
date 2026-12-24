import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}


// libonnxruntime.so for CMake (bindx_stt links it) and packaging, extracted from the resolved AARs:
// arm64-v8a from onnxruntime-android-qnn (QNN EP), x86_64 (emulator) from the CPU onnxruntime-android
// of the same version, which the QNN AAR does not ship. On x86_64 that includes the Java API's JNI bridge
// (libonnxruntime4j_jni.so): without it every ONNX session (Piper TTS) fails on the emulator with
// UnsatisfiedLinkError. On arm64 the bridge comes with the QNN AAR itself.
val ortVersion = libs.versions.onnxruntime.get()
val ortJniDir = layout.buildDirectory.dir("ort-jni")
val ortHeadersDir = layout.buildDirectory.dir("ort-headers")

// libbindx_whisper.so is built by CMake into the build directory and packaged from here.
// It is never written into src/main/jniLibs, which the build reads as a link-time input:
// docs/spec/SPEC_INFRA.md#req-infra-12, class 3.
val bindxJniLibsOut = layout.buildDirectory.dir("bindx-jniLibs")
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

val extractOnnxRuntimeHeaders by tasks.registering(Sync::class) {
    description = "Extracts ONNX Runtime $ortVersion C API headers from the AAR."
    val aar = configurations.detachedConfiguration(
        dependencies.create("com.microsoft.onnxruntime:onnxruntime-android-qnn:$ortVersion@aar"),
    ).apply { isTransitive = false }
    from({ zipTree(aar.singleFile) }) {
        include("headers/**")
        eachFile { path = path.removePrefix("headers/") }
        includeEmptyDirs = false
    }
    into(ortHeadersDir)
}

android {
    namespace = "org.bindx.runtime"
    compileSdk = 36
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "org.bindx.runtime"
        minSdk = 27
        targetSdk = 36
        versionCode = 18
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }


        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
                arguments += "-DGGML_OPENMP=OFF"
                if (providers.gradleProperty("bindx.vulkan").orNull == "true") arguments += "-DBINDX_VULKAN=ON"
                arguments += "-DBINDX_ORT_JNI_DIR=${ortJniDir.get().asFile.invariantSeparatorsPath}"
                arguments += "-DBINDX_ORT_HEADERS_DIR=${ortHeadersDir.get().asFile.invariantSeparatorsPath}"
                arguments += "-DBINDX_JNILIBS_OUT=${bindxJniLibsOut.get().asFile.invariantSeparatorsPath}"
            }
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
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

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(ortJniDir)
            jniLibs.srcDir(bindxJniLibsOut)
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
            keepDebugSymbols.add("**/libQnnHtp*Skel.so")
            keepDebugSymbols.add("**/libggml-htp-*.so")
            useLegacyPackaging = true
            excludes += "**/libomp.so"
            // Exclude legacy Hexagon HTP skels, keeping V73 (SM8550), V75 (SM8650), V79 (SM8750), V81 (SM8850), and V85 (SM8975)
            excludes += "**/libQnnHtpV68*.so"
            excludes += "**/libQnnHtpV69*.so"
            pickFirsts += "**/libQnn*.so"
            pickFirsts += "**/libc++_shared.so"
            pickFirsts += "**/libonnxruntime.so"
            pickFirsts += "**/liblitertlm_jni.so"
        }
    }
}

tasks.named("preBuild") { dependsOn(extractOnnxRuntime, extractOnnxRuntimeHeaders) }

// Whole-variant native library declaration: every .so packaged into an assembled APK
// (first-party CMake outputs, QAIRT runtime, Sherpa prebuilt, and AAR JNI dependencies)
// must match this set per ABI so neither a missing build output nor an unreviewed AAR
// native library can ship silently.
val bindxDeclaredNativeLibs = mapOf(
    "arm64-v8a" to setOf(
        "libbindx_ipc.so",
        "libbindx_llama.so",
        "libbindx_qnn.so",
        "libbindx_stt.so",
        "libbindx_whisper.so",
        "libggml-htp-v79.so",
        "liblfm3_htp_v79.so",
        "libsherpa-onnx-c-api.so",
        "libQnnHtp.so",
        "libQnnHtpPrepare.so",
        "libQnnHtpV73Skel.so",
        "libQnnHtpV73Stub.so",
        "libQnnHtpV75Skel.so",
        "libQnnHtpV75Stub.so",
        "libQnnHtpV79Skel.so",
        "libQnnHtpV79Stub.so",
        "libQnnHtpV81Skel.so",
        "libQnnHtpV81Stub.so",
        "libQnnHtpV85Skel.so",
        "libQnnHtpV85Stub.so",
        "libQnnSystem.so",
        "libonnxruntime.so",
        "libonnxruntime4j_jni.so",
        "liblitertlm_jni.so",
        "libLiteRtCompilerPlugin_Qualcomm.so",
        "libLiteRtDispatch_Qualcomm.so",
        "libtensorfold_vulkan.so",
        "libbindx_tensorfold_jni.so",
        "libandroidx.graphics.path.so",
    ),
    "x86_64" to setOf(
        "libbindx_ipc.so",
        "libbindx_llama.so",
        "libbindx_qnn.so",
        "libbindx_stt.so",
        "libbindx_whisper.so",
        "libsherpa-onnx-c-api.so",
        "libonnxruntime.so",
        "libonnxruntime4j_jni.so",
        "liblitertlm_jni.so",
        "libbindx_tensorfold_jni.so",
        "libandroidx.graphics.path.so",
    ),
)

val checkNativeLibrarySet by tasks.registering {
    group = "verification"
    description =
        "Fails when an assembled APK's native library set diverges " +
        "(missing or unexpected .so, or undeclared ABI) from what the build declares."
    val apks = layout.buildDirectory.dir("outputs/apk")
    inputs.dir(apks)
    doLast {
        val built = apks.get().asFile.walkTopDown().filter { it.name.endsWith(".apk") }.toList()
        require(built.isNotEmpty()) { "checkNativeLibrarySet: no APK under ${apks.get().asFile}; assemble before checking." }
        val problems = mutableListOf<String>()
        built.forEach { apk ->
            val present = ZipFile(apk).use { zip ->
                zip.entries().asSequence()
                    .map { it.name }
                    .filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .map { it.removePrefix("lib/").split("/") }
                    .groupBy({ it[0] }, { it[1] })
                    .mapValues { (_, names) -> names.toSet() }
            }
            val missingAbis = bindxDeclaredNativeLibs.keys - present.keys
            if (missingAbis.isNotEmpty()) {
                problems += "${apk.name} is missing declared ABI(s) ${missingAbis.toSortedSet()}"
            }
            for ((abi, names) in present) {
                val declared = bindxDeclaredNativeLibs[abi]
                if (declared == null) {
                    problems += "${apk.name} carries undeclared ABI [$abi]: ${names.toSortedSet()}"
                    continue
                }
                val missing = declared - names
                if (missing.isNotEmpty()) {
                    problems += "${apk.name} [$abi] is missing ${missing.toSortedSet()}"
                }
                val unexpected = names - declared
                if (unexpected.isNotEmpty()) {
                    problems += "${apk.name} [$abi] carries unexpected ${unexpected.toSortedSet()}"
                }
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "APK native library set diverges from the build declaration " +
                    "(docs/spec/SPEC_INFRA.md#req-infra-12):\n  " + problems.joinToString("\n  ") +
                    "\nEvery packaged .so must be declared by the build, and no declared .so may be absent.",
            )
        }
        logger.lifecycle("checkNativeLibrarySet: ${built.size} APK(s) match the declared whole-variant native library set exactly.")
    }
}

tasks.matching { it.name == "assembleDebug" || it.name == "assembleRelease" }.configureEach { finalizedBy(checkNativeLibrarySet) }
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") || (it.name.startsWith("merge") && it.name.endsWith("JniLibFolders")) }
    .configureEach { dependsOn(extractOnnxRuntime, extractOnnxRuntimeHeaders) }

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
    // Play Install Referrer & In-App Updates (local Binder IPC only; zero INTERNET permission per SEC-01)
    implementation("com.android.installreferrer:installreferrer:2.2")
    implementation(libs.play.app.update.ktx)
    // Upgrade transitive androidx.fragment pulled by Play Core (lintVitalRelease InvalidFragmentVersionForActivityResult)
    implementation(libs.androidx.fragment.ktx)

    // ONNX Runtime Android Engine, QNN build (CPU plus the QNN execution provider for EPContext graphs).
    // The QNN libraries come from jniLibs (QAIRT 2.52.1), not the AAR's qnn-runtime dependency.
    implementation(libs.onnxruntime.android) {
        exclude(group = "com.qualcomm.qti", module = "qnn-runtime")
    }

    // Runtime Submodules & Engines
    implementation(project(":bindx-common"))
    implementation(project(":engine-litert"))
    implementation(project(":engine-tensorfold"))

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
apply(from = rootProject.file("gradle/release-signing.gradle"))
apply(from = rootProject.file("gradle/play-publishing.gradle"))

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}
