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

rootProject.name = "FreeRaven"

// Module layout: see README.md, "Project layout". Modules without code yet are empty
// placeholders; they fill up phase by phase.
include(
    ":app",
    ":core:ui",
    ":core:data",
    ":core:model",
    ":inference:llm",
    ":inference:speech",
    ":inference:embed",
    ":inference:cloud",
    ":orchestrator",
    ":capabilities",
    ":gallery",
    ":imagegen",
    ":shell",
    ":web",
    ":reports",
    ":connectors",
    ":voice",
    ":assistant",
    ":screen",
    ":security",
    ":freebird",
)
