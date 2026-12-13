pluginManagement {
    // The Gradle plugin portal first (it serves every plugin marker and redirects to Maven Central), then Google for
    // the Android Gradle plugin only, then Maven Central directly. Taken from NightBaseline (its ADR 0012).
    repositories {
        gradlePluginPortal()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "Cotorra"

include(":core-data")
include(":core-algo")
include(":algo-cli")
include(":wear")
include(":phone")

// Stage 1 spike for the OPPO Watch X3 (ADR 0002): never released, own applicationId (shared by watch and phone).
include(":spike-wear")
project(":spike-wear").projectDir = file("tools/spike-wear")
include(":spike-phone")
project(":spike-phone").projectDir = file("tools/spike-phone")
