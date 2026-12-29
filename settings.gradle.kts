pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
        mavenCentral()
    }
}

rootProject.name = "FoldSlice"

include(
    ":slicer-core",
    ":bambu-3mf",
    ":bambu-lan",
    ":viewport-3d",
    ":cad-script",
    ":app",
)
