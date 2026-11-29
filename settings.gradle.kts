pluginManagement {
    repositories { gradlePluginPortal(); mavenCentral(); google() }
}

dependencyResolutionManagement {
    repositories { mavenCentral(); google() }
}

rootProject.name = "SubFlow"
include(":subtitle")
include(":translation")
include(":translation-android")
include(":app")
