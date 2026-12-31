pluginManagement {
    repositories {
        // Local repo first: Java TCP egress is blocked in the build VM,
        // dependencies are pre-fetched by tools/fetch_deps.py.
        maven { url = uri("file:///home/hatch/workspace/tools/local-maven") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/workspace/tools/local-maven") }
        google()
        mavenCentral()
    }
}
rootProject.name = "QianxiaPlayer"
include(":app")
