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
        mavenLocal()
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

// Core IPC contracts and client SDK
include(":core-aidl")
include(":hub-client-sdk")

// Standalone Android Applications
include(":ai-hub")
include(":ai-model-manager")

// Showcase Spoke Applications
include(":samples:sample-spoke-chat")
include(":samples:sample-smart-notes")
