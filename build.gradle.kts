// Top-level build file: plugin versions shared by all modules.
plugins {
    id("com.android.application") version "9.5.3" apply false
    // Kotlin is compiled by the Android plugin itself (built-in Kotlin, AGP 9+), so there is no
    // separate Kotlin plugin to apply. The Compose compiler plugin's version is the Kotlin version
    // of the whole build: it brings the matching Kotlin Gradle plugin along.
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // Room's code generator.
    id("com.google.devtools.ksp") version "2.3.16" apply false
}
