import java.net.URI
import java.security.MessageDigest
import java.util.Properties

val SHERPA_VERSION = "1.13.8"
val SHERPA_AAR = "sherpa-onnx-static-link-onnxruntime-$SHERPA_VERSION.aar"
val SHERPA_SHA256 = "b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471"

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.wakelark"
    compileSdk = 35

    defaultConfig {
        // The phone is arm64; the other ABIs only added ~50 MB of native libraries.
        ndk { abiFilters += listOf("arm64-v8a") }
        applicationId = "app.wakelark"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 34
        versionCode = 25
        versionName = "0.85"

        // Install-specific defaults live in the gitignored local.properties, so a clean
        // checkout builds an app with no server address and diagnostics upload off:
        //   voice.serverUrl=http://your-server:8091
        //   voice.diagUpload=true
        //   voice.sttVocabulary=Alice,Springfield,Acme
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
        }
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"" + local.getProperty("voice.serverUrl", "") + "\"")
        buildConfigField("boolean", "DIAG_UPLOAD_DEFAULT", local.getProperty("voice.diagUpload", "false"))
        buildConfigField("String", "STT_VOCABULARY", "\"" + local.getProperty("voice.sttVocabulary", "").replace("\"", "") + "\"")
    }

    // The release key lives outside the repo (WAKELARK_SIGNING, a properties file with storeFile, storePassword,
    // keyAlias, keyPassword). Without it the release build is left unsigned, so a fresh clone still builds.
    val releaseSigning = (System.getenv("WAKELARK_SIGNING") ?: "${System.getProperty("user.home")}/.config/wakelark-signing/signing.properties")
        .let { file(it) }.takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (releaseSigning != null) create("release") {
            storeFile = file(releaseSigning.getProperty("storeFile"))
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            isDebuggable = true
        }
        // tools/emu-smoke.sh: the debug build for an x86_64 emulator. The shipped debug APK stays
        // arm64-only and test-hook-free; this one carries the x86_64 wake-word library and src/emulator
        // (the test hook and stand-in speech services), which no other build type has.
        create("emulator") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            ndk { abiFilters.clear(); abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // No signing file: leave the APK unsigned (never the debug key) and say so. Sign it yourself before use (docs/DEVELOPMENT.md).
            signingConfig = signingConfigs.findByName("release")
            if (signingConfig == null) logger.warn("Wakelark: release APK is unsigned (no signing file). Sign it before you install or share it.")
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
        viewBinding = true
        buildConfig = true
    }

    lint {
        // The app is English only, and every flagged line is a live readout on the Diagnostics page
        // (versions, error codes, mic levels): there is nothing to translate.
        disable += "SetTextI18n"
    }

    // androidTest runs the real OpenCV tracker on the x86_64 emulator (the debug build is arm64 only)
    testBuildType = "emulator"
    testOptions {
        unitTests.isReturnDefaultValues = true
        // DebugHooksReflectionGuardTest reads the emulator build's source: without this a change there leaves the test up to date and skipped.
        unitTests.all { it.inputs.dir("src/emulator") }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    applicationVariants.all {
        outputs.forEach { output ->
            if (output is com.android.build.gradle.internal.api.ApkVariantOutputImpl) {
                output.outputFileName = "wakelark.apk"
            }
        }
    }
}

configurations.all {
    resolutionStrategy {
        // Fix: androidx.annotation.experimental.R is defined by multiple dependencies
        // Force consistent version to avoid duplicate class errors
        force("androidx.annotation:annotation-experimental:1.4.1")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")

    // Voice photo: one still from the back camera, no preview
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    // Camera mode: LifecycleCameraController + PreviewView (camera/CameraActivity.kt)
    implementation("androidx.camera:camera-view:1.4.1")

    // Scene tracking for live boxes (camera/SceneTracker.kt): optical flow, homography, ORB. Native libs follow the ABI filters above.
    implementation("org.opencv:opencv:4.14.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")

    // Markdown rendering
    implementation("io.noties.markwon:core:4.6.2")

    // On-device wake phrase spotting (Apache-2.0). Not in Maven; fetched into app/libs by
    // the fetchSherpaOnnx task below and checked against its SHA-256.
    implementation(files("libs/$SHERPA_AAR"))

    // STT — Android built-in SpeechRecognizer (fully free)
    // TTS — Android built-in TextToSpeech (fully free)
    // Both part of Android framework, no separate deps needed

    // Encrypted SharedPreferences (for secure token storage)
    implementation("androidx.security:security-crypto:1.1.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // Real org.json for JVM unit tests (android.jar stubs break JSONObject.opt)
    testImplementation("org.json:json:20240303")
}

// Download the sherpa-onnx AAR once (it is too big to keep in git) and verify it.
val fetchSherpaOnnx by tasks.registering {
    val out = file("libs/$SHERPA_AAR")
    outputs.file(out)
    doLast {
        if (!out.exists()) {
            out.parentFile.mkdirs()
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SHERPA_VERSION/$SHERPA_AAR"
            logger.lifecycle("Downloading $url")
            URI(url).toURL().openStream().use { input -> out.outputStream().use { o -> input.copyTo(o) } }
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(out.readBytes()).joinToString("") { "%02x".format(it) }
        if (sha != SHERPA_SHA256) {
            out.delete()
            throw GradleException("$SHERPA_AAR checksum mismatch: $sha")
        }
    }
}
tasks.named("preBuild") { dependsOn(fetchSherpaOnnx) }
