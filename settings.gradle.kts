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

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    exclusiveContent {
      forRepository {
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
      }
      filter {
        includeModule("org.robolectric", "android-all-instrumented")
        includeModule("org.robolectric", "android-all")
      }
    }
    mavenCentral()
    maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
  }
}

rootProject.name = "AutoSpot"

include(":app")
