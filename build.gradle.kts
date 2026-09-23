// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.sonarqube)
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
