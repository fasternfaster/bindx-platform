// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.sonarqube)
    alias(libs.plugins.spotless)
    alias(libs.plugins.cpd)
    alias(libs.plugins.play.publisher) apply false
}

// Scanner reads SONAR_TOKEN from the environment. Do not put the token in this file.
sonar {
    properties {
        property("sonar.projectKey", "bindx-platform")
        property("sonar.projectName", "BindX Platform")
        property("sonar.host.url", "http://localhost:9000")
    }
}

subprojects {
    sonar {
        // Community Build does not analyze C++. Drop vendored llama/whisper/sherpa/QNN
        // and packaged binaries so the scan stays on first-party Kotlin and Java.
        val exclusions = buildList {
            add("**/*.onnx")
            add("**/*.so")
            add("**/*.bin")
            add("**/*.gguf")
            add("**/*.litertlm")
            add("**/*.safetensors")
            add("**/*.wav")
            if (path == ":bindx-service") {
                add("src/main/cpp/**")
                add("src/main/jniLibs/**")
            }
        }
        properties {
            property("sonar.exclusions", exclusions.joinToString(","))
        }
    }

    // The scanner imports build/reports/lint-results-debug.xml. lintDebug writes that file.
    val module = this
    listOf("com.android.application", "com.android.library").forEach { pluginId ->
        pluginManager.withPlugin(pluginId) {
            rootProject.tasks.named("sonar").configure {
                dependsOn(module.tasks.named("lintDebug"))
            }
        }
    }
}

// INFRA-06: Spotless + ktlint for first-party Kotlin / Gradle Kotlin DSL only.
// Explicitly excludes git submodules and vendored/native trees (see git submodule status / .gitmodules).
// First pass focuses on formatting; Compose/Android style lints that are not auto-format-safe are disabled
// (PascalCase @Composable, TAG constants, wildcard imports, filename, long lines, kdoc placement).
spotless {
    val ktlintTuning = mapOf(
        "ktlint_code_style" to "android_studio",
        "ktlint_standard_no-wildcard-imports" to "disabled",
        "ktlint_standard_property-naming" to "disabled",
        "ktlint_standard_function-naming" to "disabled",
        "ktlint_standard_filename" to "disabled",
        "ktlint_standard_max-line-length" to "disabled",
        "ktlint_standard_kdoc" to "disabled",
        "ktlint_standard_backing-property-naming" to "disabled",
        "ij_kotlin_allow_trailing_comma" to "true",
        "ij_kotlin_allow_trailing_comma_on_call_site" to "true",
    )
    kotlin {
        target("**/*.kt")
        targetExclude(
            "**/build/**",
            "**/.cxx/**",
            "**/generated/**",
            "**/external/**",
            "**/third_party/**",
            "archive/**",
            // Git submodules (.gitmodules)
            "bindx-service/src/main/cpp/llama.cpp/**",
            "bindx-service/src/main/cpp/stable-diffusion.cpp/**",
            // Vendored / native / third-party C++ trees (no first-party Kotlin, but keep out of target walks)
            "bindx-service/src/main/cpp/qnn/**",
            "bindx-service/src/main/cpp/sherpa-onnx/**",
            "bindx-service/src/main/cpp/whisper.cpp/**",
            "bindx-service/src/main/cpp/vulkan_include/**",
        )
        ktlint().editorConfigOverride(ktlintTuning)
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("**/*.gradle.kts")
        targetExclude(
            "**/build/**",
            "**/.gradle/**",
            "bindx-service/src/main/cpp/llama.cpp/**",
            "bindx-service/src/main/cpp/stable-diffusion.cpp/**",
        )
        ktlint().editorConfigOverride(ktlintTuning)
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// INFRA-11: PMD CPD (Copy-Paste Detector) for first-party Kotlin / Java.
// Same exclude set as Spotless (submodules, qnn, sherpa, whisper, llama.cpp,
// stable-diffusion.cpp, build, .cxx, generated, third_party, etc.).
// CPD is the local/CI clone detector; SonarQube duplication is separate (see docs/TESTING.md).
cpd {
    language = "kotlin"
    // PMD 7.7+ ships Kotlin CPD support used by gradle-cpd-plugin 3.5
    toolVersion = "7.7.0"
    minimumTokenCount = 100
}

val cpdExcludePatterns = listOf(
    "**/build/**",
    "**/.cxx/**",
    "**/generated/**",
    "**/external/**",
    "**/third_party/**",
    "archive/**",
    // Git submodules (.gitmodules)
    "bindx-service/src/main/cpp/llama.cpp/**",
    "bindx-service/src/main/cpp/stable-diffusion.cpp/**",
    // Vendored / native / third-party C++ trees
    "bindx-service/src/main/cpp/qnn/**",
    "bindx-service/src/main/cpp/sherpa-onnx/**",
    "bindx-service/src/main/cpp/whisper.cpp/**",
    "bindx-service/src/main/cpp/vulkan_include/**",
)

tasks.named<de.aaschmid.gradle.plugins.cpd.Cpd>("cpdCheck") {
    encoding = "UTF-8"
    // Baseline: report duplicates without failing the build; tighten later in CI.
    ignoreFailures = true
    minimumTokenCount = 100
    reports {
        text.required.set(true)
        xml.required.set(true)
    }
    setSource(
        fileTree(rootDir) {
            include("**/*.kt")
            exclude(cpdExcludePatterns)
        },
    )
}

// Tiny first-party Java surface (none today); keep a parallel task for future .java.
// toolVersion lives on the cpd {} extension (not on Cpd tasks).
tasks.register<de.aaschmid.gradle.plugins.cpd.Cpd>("cpdJavaCheck") {
    description = "Run PMD CPD on first-party Java (Spotless-aligned excludes)."
    group = "verification"
    language = "java"
    minimumTokenCount = 100
    encoding = "UTF-8"
    ignoreFailures = true
    reports {
        text.required.set(true)
        xml.required.set(true)
    }
    setSource(
        fileTree(rootDir) {
            include("**/*.java")
            exclude(cpdExcludePatterns)
            exclude("**/.gradle/**")
        },
    )
}

tasks.named("cpdCheck").configure {
    dependsOn("cpdJavaCheck")
}
