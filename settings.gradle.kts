pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        maven { url = uri("https://jitpack.io") } // Для Tesseract4Android
    }
}

rootProject.name = "DocScanLite"
include(":app")
include(":desktopApp")
include(":shared-ui")
include(":domain")
include(":data")
include(":core")
include(":image-processing")
include(":ocr")
include(":export")
