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
        val localMaven = generateSequence(rootDir) { it.parentFile }
            .map { java.io.File(it, ".tools/maven") }
            .firstOrNull { it.isDirectory }
        if (localMaven != null) {
            maven { url = uri(localMaven) }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "A2HHookFullCompanion"
include(":app")
