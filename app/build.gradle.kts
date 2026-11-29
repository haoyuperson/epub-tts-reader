import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.tingshu.reader"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.tingshu.reader"
        minSdk = 26
        targetSdk = 35
        // CI passes its run number so every new build installs over the previous one.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0.0"

        ndk {
            // sherpa-onnx ships native code for these ABIs; 32-bit x86 is left out to save space.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        // A fixed debug key committed to the repo, so APKs from different CI runs (each on a fresh
        // machine) share one signature and can be installed over each other. Not a secret.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // targetSdk 35 is a deliberate product decision (see PLAN.md); compileSdk is newer.
        disable += "OldTargetApi"
        warningsAsErrors = false
        abortOnError = true
    }

    packaging {
        // Compress the large onnxruntime / sherpa-onnx native libraries inside the APK.
        jniLibs { useLegacyPackaging = true }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// ---------------------------------------------------------------------------------------------
// sherpa-onnx is distributed as an AAR on GitHub releases (not on Maven Central). The binary is
// not committed: this task downloads the pinned version and verifies its SHA-256 before use.
val sherpaOnnxVersion = "2.0.3"
val sherpaOnnxSha256 = "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar").asFile

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val downloadSherpaOnnx = tasks.register("downloadSherpaOnnx") {
    group = "build setup"
    description = "Downloads the pinned sherpa-onnx Android AAR into app/libs and verifies its checksum."
    val target = sherpaOnnxAar
    val version = sherpaOnnxVersion
    val expected = sherpaOnnxSha256
    outputs.file(target)
    outputs.upToDateWhen { target.isFile && sha256(target) == expected }
    doLast {
        if (target.isFile && sha256(target) == expected) return@doLast
        target.parentFile.mkdirs()
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/sherpa-onnx-$version.aar"
        logger.lifecycle("Downloading $url")
        val temp = File(target.parentFile, target.name + ".tmp")
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        try {
            if (connection.responseCode != 200) {
                throw GradleException("Download of $url failed: HTTP ${connection.responseCode}")
            }
            connection.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
        } finally {
            connection.disconnect()
        }
        val actual = sha256(temp)
        if (actual != expected) {
            temp.delete()
            throw GradleException("Checksum mismatch for sherpa-onnx $version: expected $expected, got $actual")
        }
        if (!temp.renameTo(target)) throw GradleException("Cannot move $temp to $target")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.jsoup)
    implementation(libs.commons.compress)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(files(sherpaOnnxAar).builtBy(downloadSherpaOnnx))

    testImplementation(libs.junit)
    testImplementation(libs.kxml2)
}
