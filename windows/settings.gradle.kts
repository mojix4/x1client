// X1 for Windows: a separate Gradle build, so the Android app (../app) is never touched by it.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}
rootProject.name = "x1-windows"
