pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "control"
include(":app", ":ui-ownership-lint")
include(":android-mcp-provider", ":samples:mcp-provider")
apply(from = "gradle/native-ui.settings.gradle")
