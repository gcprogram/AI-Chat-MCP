plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.aichatmcp.voicestudio"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.aichatmcp.voicestudio"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Gemeinsamer Signaturschlüssel aller Apps (nicht im Git): Fehlt er, bricht der Build ab, statt still einen neuen zu erzeugen, mit dem
    // das Handy keine Updates mehr annimmt. Builds, die nicht aufs Handy kommen: -PtemporaryKey
    if (!project.hasProperty("temporaryKey")) signingConfigs.getByName("debug") { storeFile = rootProject.file("../../Android_Signaturschluessel/debug.keystore") }
    buildTypes {
        release {
            isMinifyEnabled = false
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
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    // Die Satzlisten liegen einmal im Repo (tools/voice) und werden beim Build als Assets übernommen.
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/studio-assets"))
}

val copySentences by tasks.registering(Copy::class) {
    from("../../tools/voice") { include("sentences_en.txt", "sentences_standard_de.txt") }
    into(layout.buildDirectory.dir("generated/studio-assets/sentences"))
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(copySentences) }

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
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
