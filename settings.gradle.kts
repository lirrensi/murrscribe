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

rootProject.name = "murrscribe"

// More modules, on purpose (owner decision 2026-12-29): separation first,
// so custom engines/models/features can be added without touching the core.
include(
    ":app",
    ":core",
    ":audio",
    ":engine-tinyasr",
    ":engine-sherpa",
    ":engine-remote",
    ":engine-fake",
    ":text-rules",
    ":model-manager",
    ":feature-floating",
)
