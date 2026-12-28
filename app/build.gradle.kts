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
        versionCode = 35
        versionName = "1.21.0"
        ndk {
            // ARM only: real Android TV boxes + ARM-translation PC players.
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
            // R8 code+resource shrinking (full keeps for Media3/Jsoup/Coil so
            // playback and posters stay intact).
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
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
