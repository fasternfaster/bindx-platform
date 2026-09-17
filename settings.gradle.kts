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
    }
}

rootProject.name = "ai-hub-android"

// Core IPC contracts and client SDK
include(":core-aidl")
include(":hub-client-sdk")

// Standalone Android Applications
include(":ai-hub")
include(":ai-model-manager")

// Showcase Spoke Applications
include(":samples:sample-spoke-chat")
include(":samples:sample-smart-notes")
