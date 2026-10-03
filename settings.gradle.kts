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

includeBuild("../bindx-open") {
    dependencySubstitution {
        substitute(module("org.bindx:spec")).using(project(":spec"))
        substitute(module("org.bindx:client")).using(project(":sdk"))
    }
}

// Core Runtime Modules & Engines
include(":bindx-common")
include(":audio-duplex")
include(":engine-litert")

// Standalone Android Applications
include(":bindx-service")
include(":bindx-ui")

// Showcase Applications
include(":apps:spoke-chat")
include(":apps:smart-notes")
