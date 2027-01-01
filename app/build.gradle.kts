plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Version: 0.1.N where N is the git commit count, so it rises with every commit with nothing to
// bump by hand. Builds between commits share N; the build time and "+dirty" tell those apart in
// Settings → About. Falls back to 0 / "unknown" when git isn't available (e.g. a source zip).
fun git(vararg args: String): String? = try {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
} catch (e: Exception) {
    null
}

val commitCount = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 0
val commitHash = git("rev-parse", "--short", "HEAD") ?: "unknown"
val isDirty = git("status", "--porcelain") != null
val buildTimeMillis = System.currentTimeMillis()

// The release key lives outside the repo.
val keystore = providers.environmentVariable("ALTRAPLAYERMOBILE_KEYSTORE").orNull

android {
    namespace = "com.altraplayer.mobile"
    compileSdk = 35

    defaultConfig {
        // Can never change once the app is on the Play Store.
        applicationId = "com.jezric.altraplayer.mobile"
        minSdk = 24
        targetSdk = 35
        // versionCode must never go down for an install over an existing one; the commit
        // count only grows (as long as history isn't rewritten), and 1 was the old fixed value.
        versionCode = maxOf(commitCount, 1)
        versionName = "0.1.$commitCount"

        buildConfigField("String", "GIT_COMMIT", "\"$commitHash${if (isDirty) "+dirty" else ""}\"")
        buildConfigField("long", "BUILD_TIME_MILLIS", "${buildTimeMillis}L")

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("ALTRAPLAYERMOBILE_KEYSTORE_PASSWORD")
                keyAlias = "altraplayermobile"
                keyPassword = System.getenv("ALTRAPLAYERMOBILE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Without the key it can still be tried on a phone, but not published.
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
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
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.navigation.compose)

    // Media3 / ExoPlayer — the audio engine (FLAC, MP3, WAV, ... + gapless)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)

    // Room — local database for playlists, favorites, play counts, saved queue
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Album artwork loading
    implementation(libs.coil.compose)

    // Album-art derived theming on the Now Playing screen
    implementation(libs.androidx.palette.ktx)

    // Persisted user settings (theme, sort, view mode)
    implementation(libs.androidx.datastore.preferences)

    // Drag-and-drop reordering for the play queue (Apache-2.0)
    implementation(libs.reorderable)

    // WebSocket server for the remote-control feature (MIT)
    implementation(libs.java.websocket)
    runtimeOnly(libs.slf4j.nop)

    // JVM unit tests (test classpath only — not packaged into the app)
    testImplementation(libs.junit)
}
