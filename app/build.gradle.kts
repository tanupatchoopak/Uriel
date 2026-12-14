import java.util.Locale
import java.util.Properties

// Force Gregorian calendar for MS-DOS timestamp compatibility (fixes VerifyException for Buddhist calendar users)
Locale.setDefault(Locale.US)

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.archangel.assistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.archangel.assistant"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        // Matches the official vosk-android-demo's abiFilters — keeps the native
        // library set to exactly what vosk-android/jna ship for, which is also part
        // of the reference config known to build cleanly with these dependencies.
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64", "x86")
        }

        // Read from local.properties rather than hard-coded, so the value belongs to
        // this checkout instead of the source. It is not a secret — the OAuth flow is
        // PKCE precisely because a sideloaded APK cannot keep one — but a build with no
        // ID should fail loudly at the feature, not silently produce broken auth URLs,
        // which is what the isBlank() check in SpotifyAuth is for.
        val spotifyClientId = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }
                ?.inputStream()?.use { load(it) }
        }.getProperty("spotify.clientId", "")
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"$spotifyClientId\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // Needed for the BuildConfig.DEBUG-guarded adb command hook in OverlayService;
        // AGP 8 no longer generates BuildConfig unless asked.
        buildConfig = true
    }

    // vosk-android and jna both bundle libc++_shared.so per-ABI; without this the
    // build fails with a duplicate native library error.
    packaging {
        jniLibs.pickFirsts.add("lib/*/libc++_shared.so")
    }

    testOptions {
        unitTests {
            // The parsers log through android.util.Log, whose android.jar stub throws
            // "not mocked" by default; returning defaults turns those calls into no-ops
            // so the logic under test stays runnable as plain JVM code.
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    // For LifecycleResumeEffect: the Spotify link is made in the browser, so this
    // screen has to re-read it on resume rather than trusting recomposition.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // Offline, grammar-constrained speech recognition for always-on wake-word spotting.
    // Both need the @aar classifier (matching the official vosk-android-demo's
    // build.gradle exactly) — without it on vosk-android, Gradle resolves a
    // differently-packaged artifact that trips a known AGP zip-merge bug
    // (VerifyException in MsDosDateTimeUtils.packDate on mergeDebugJavaResource).
    // Note: If you still see this error, ensure the system locale uses Gregorian
    // calendar (added Locale.setDefault fix at the top of this file).
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")

    // On-device LLM (Phase 2). Resolves from google(), not mavenCentral().
    // Pinned deliberately rather than using "latest.release": the runtime and the
    // downloaded .litertlm model file have to stay compatible, and a silent runtime
    // bump could break a 2GB model the user already has on disk.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")

    testImplementation("junit:junit:4.13.2")
}
