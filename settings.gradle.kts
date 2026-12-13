pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
}

rootProject.name = "bindx-platform"

val openPinFile = file("bindx-open.rev")
val openDir = file("../bindx-open")
if (openPinFile.isFile && openDir.isDirectory) {
    runCatching {
        val pinned = openPinFile.readText().trim()
        val proc = ProcessBuilder("git", "-C", openDir.absolutePath, "rev-parse", "HEAD")
            .redirectErrorStream(true)
            .start()
        if (proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && proc.exitValue() == 0) {
            val actual = proc.inputStream.bufferedReader().readText().trim()
            if (pinned.isNotEmpty() && actual.isNotEmpty() && !actual.equals(pinned, ignoreCase = true)) {
                println(
                    "WARNING: ../bindx-open is at $actual, but bindx-open.rev pins $pinned. " +
                        "Run 'python scripts/check_ipc_pairing.py --update-pin' to update the pin.",
                )
            }
        }
    }
}

includeBuild("../bindx-open") {
    dependencySubstitution {
        substitute(module("dev.bindx:spec")).using(project(":spec"))
        substitute(module("dev.bindx:client")).using(project(":sdk"))
        substitute(module("dev.bindx:client-ui")).using(project(":sdk-ui"))
        substitute(module("dev.bindx:client-vad")).using(project(":sdk-vad"))
    }
}

// Core Runtime Modules & Engines
include(":bindx-common")
include(":audio-duplex")
include(":engine-litert")
include(":engine-tensorfold")

// Standalone Android Applications
include(":bindx-service")
include(":bindx-ui")

// Showcase Applications
include(":apps:spoke-chat")
include(":apps:smart-notes")
