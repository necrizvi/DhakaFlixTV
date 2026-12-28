plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dhakaflix.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dhakaflix.tv"
        minSdk = 21
        targetSdk = 34
        versionCode = 34
        versionName = "1.20.14"
        ndk {
            // ARM only: real Android TV boxes + ARM-translation PC players.
            // Halves the APK (libvlc .so files dominate the size).
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            // Audit S-02: credentials no longer live in this script. They come
            // from gradle.properties (gitignored) or the environment, so the
            // committed tree carries no signing secrets.
            storeFile = file(System.getenv("DF_KEYSTORE") ?: "../signing/dhakaflix.keystore")
            storePassword = (project.findProperty("DF_STORE_PASS") as String?) ?: ""
            keyAlias = (project.findProperty("DF_KEY_ALIAS") as String?) ?: "dhakaflix"
            keyPassword = (project.findProperty("DF_KEY_PASS") as String?) ?: ""
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            // R8 code+resource shrinking with the rules in proguard-rules.pro
            // (full keeps for LibVLC/Jsoup/Coil so playback and posters stay intact).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Back-port Java 8 APIs (java.util.function, ThreadLocal.withInitial) to
        // API 21-25 devices — without this, okhttp/jsoup crash on Android < 8.
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES",
            "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/INDEX.LIST",
            "META-INF/*.kotlin_module", "DebugProbesKt.bin"
        )
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("io.coil-kt:coil:2.6.0")
    implementation("org.videolan.android:libvlc-all:3.6.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
