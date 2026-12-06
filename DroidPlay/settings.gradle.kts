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
        // LibretroDroid (libretro frontend library, GPL-3.0) is published on JitPack.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.swordfish90") }
        }
    }
}
rootProject.name = "DroidPlay"
include(":app")
