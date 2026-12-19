// Top-level build file. AGP 9 ships built-in Kotlin, so there is no kotlin-android plugin;
// the Compose compiler plugin's version pins the Kotlin Gradle plugin version.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
