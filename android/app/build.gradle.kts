import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.aichatmcp"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    // Wohin Meldungen über KI-Antworten gehen (android/report.properties, nicht im Repo; Vorlage report.properties.example)
    val reportProps = file("../report.properties").takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    fun reportValue(key: String) = (reportProps?.getProperty(key) ?: "").trim().replace("\\", "").replace("\"", "")

    defaultConfig {
        buildConfigField("String", "REPORT_EMAIL", "\"${reportValue("reportEmail")}\"")
        buildConfigField("String", "REPORT_URL", "\"${reportValue("reportUrl")}\"")
        applicationId = "app.aichatmcp"
        minSdk = 26
        targetSdk = 36 // Google Play verlangt für neue Apps und Updates ab 31.08.2026 Android 16 (API 36)
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // Handys; um das Handy-Modell im Emulator zu prüfen: -Pabis=x86_64 (dann ohne Piper/Whisper, deren Bibliotheken gibt es nur für ARM)
            abiFilters += (project.findProperty("abis") as String? ?: "arm64-v8a").split(',')
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Signierung für Google Play: Schlüssel und Passwörter stehen in android/keystore.properties (nicht im Repo, Vorlage und Anleitung:
    // docs/PLAYSTORE.md). Ohne die Datei entsteht eine unsignierte Release-Fassung (zum Prüfen des Builds).
    val keystoreProps = file("../keystore.properties").takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }
    // Gemeinsamer Signaturschlüssel aller Apps (nicht im Git): Fehlt er, bricht der Build ab, statt still einen neuen zu erzeugen, mit dem
    // das Handy keine Updates mehr annimmt. Builds, die nicht aufs Handy kommen: -PtemporaryKey
    if (!project.hasProperty("temporaryKey")) signingConfigs.getByName("debug") { storeFile = rootProject.file("../../Android_Signaturschluessel/debug.keystore") }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// llama.cpp (Modellausführung auf dem Gerät): feste Version aus llama.cpp.version, beim ersten Build per git geholt.
val llamaVersion = file("../llama.cpp.version").readText().trim()
val llamaDir = file("../third_party/llama.cpp")
val fetchLlama by tasks.registering(Exec::class) {
    onlyIf { !llamaDir.resolve("CMakeLists.txt").exists() }
    commandLine("git", "clone", "--depth", "1", "--branch", llamaVersion, "https://github.com/ggml-org/llama.cpp", llamaDir.absolutePath)
}
tasks.matching { it.name == "preBuild" || it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach { dependsOn(fetchLlama) }

// sherpa-onnx (Piper-Stimmen, Sprachausgabe ohne Internet): Version und SHA-256 stehen in sherpa-onnx.version. Die nativen Bibliotheken
// (arm64) werden beim ersten Build aus dem offiziellen GitHub-Release geholt und geprüft; die Kotlin-Schnittstelle (Tts.kt, Apache-2.0)
// liegt im Quelltext. Es ist bewusst die letzte 1.x-Version: ab 2.0 ist die Phonemisierung (espeak-ng) nicht mehr enthalten.
val sherpaInfo = file("../sherpa-onnx.version").readLines().map { it.trim() }.filter { it.isNotEmpty() }
val sherpaDir = file("../third_party/sherpa-onnx") // enthält arm64-v8a/*.so
val fetchSherpa by tasks.registering {
    val target = sherpaDir
    val version = sherpaInfo[0]
    val expectedSha = sherpaInfo[1]
    onlyIf { !target.resolve("arm64-v8a/libsherpa-onnx-jni.so").exists() }
    doLast {
        val archive = File(temporaryDir, "sherpa-onnx-android.tar.bz2")
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/sherpa-onnx-v$version-android.tar.bz2"
        uri(url).toURL().openStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == expectedSha) { "sherpa-onnx: Prüfsumme stimmt nicht ($sha statt $expectedSha)" }
        project.copy {
            from(tarTree(resources.bzip2(archive)))
            include("**/arm64-v8a/libonnxruntime.so", "**/arm64-v8a/libsherpa-onnx-jni.so")
            eachFile { relativePath = RelativePath(true, "arm64-v8a", name) }
            includeEmptyDirs = false
            into(target)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchSherpa) }
android.sourceSets["main"].jniLibs.srcDir(sherpaDir)

dependencies {
    implementation(project(":core"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") // Text aus PDF-Dateien (Upload)
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0") // Texterkennung (OCR) gescannter Dokumente
    implementation("org.jsoup:jsoup:1.19.1") // EPUB/HTML der Übersetzung (Dateileser)
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
