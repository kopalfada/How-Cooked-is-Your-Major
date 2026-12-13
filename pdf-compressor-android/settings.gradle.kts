pluginManagement {
    repositories {
        google()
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

rootProject.name = "PdfCompressor"

// engine: the lossless PDF optimizer (plain JVM library, shared by the app and the CLI)
// cli:    a command-line front end used to test the engine on a desktop JVM
// app:    the Android application
include(":engine", ":cli", ":app")
