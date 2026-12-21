plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "pl.przeor.photocleaner"
    // The current Compose libraries are built against API 37.1. This is only what the code is
    // compiled against; how the system treats the app is decided by targetSdk below.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "pl.przeor.photocleaner"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"

        ndk {
            // MediaPipe (Geo) ships its native library for four architectures, 7-15 MB each. Only
            // the one current phones use is packaged; add "armeabi-v7a" for 32-bit phones or
            // "x86_64" for an emulator on an Intel machine. The app does not install on anything
            // not listed here.
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            // Left off on purpose: MediaPipe and osmdroid ship no R8 rules, and MediaPipe is called
            // back from native code and reads protobuf fields by reflection. Shrinking needs keep
            // rules that have been proven on a device.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        // Kotlin follows targetCompatibility for its own JVM target.
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    androidResources {
        // The TFLite model is memory-mapped by MediaPipe and must stay uncompressed in the APK.
        noCompress += "tflite"
    }

    testOptions {
        // Lets the real EXIF library run in JVM unit tests: the few framework calls it makes
        // (logging, version checks) return defaults instead of throwing "not mocked".
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    // Media / metadata: Storage Access Framework helpers, EXIF read/write, thumbnails for photos
    // and video frames from content:// URIs.
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-video:3.7.0")

    // Duplicates: cache of image fingerprints.
    implementation("androidx.room3:room3-runtime:3.0.3")
    ksp("androidx.room3:room3-compiler:3.0.3")

    // Geo: on-device image embeddings (MobileNet V3) for the "looks alike" matching. The embedder
    // runs in MediaPipe's native library on top of LiteRT's native runtime. LiteRT's Java API is
    // left out: nothing in MediaPipe's classes or native code refers to it, and it would bring
    // Play "AI delivery", WorkManager and four permissions (foreground service, wake lock, start
    // at boot) into an app that never downloads a model.
    implementation("com.google.mediapipe:tasks-vision:1.5.0") {
        exclude(group = "com.google.ai.edge.litert", module = "litert-api")
    }

    // Geo: OpenStreetMap view for picking a location by hand; needs no API key.
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    // A real SQLite for the JVM, so the database code is tested against an actual database.
    testImplementation("androidx.sqlite:sqlite-bundled-jvm:2.7.1")
}
