plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "it.smartparking.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.smartparking.android"
        minSdk = 29 // Android 10: permesso di localizzazione in background separato
        targetSdk = 35
        versionCode = 7
        versionName = "0.3.4-alpha"
        // Fase 2: gestore e pagamenti simulati. Diventa false solo con integrazioni reali (Fase 3).
        buildConfigField("boolean", "SIMULATION_MODE", "true")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Un APK per processore (la mappa 3D porta librerie native per ognuno) più uno universale.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildTypes {
        debug {
            // Solo debug: consente un server di sviluppo in HTTP sulla rete locale.
            manifestPlaceholders["usesCleartext"] = "true"
        }
        release {
            manifestPlaceholders["usesCleartext"] = "false"
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("roborazzi.test.record", "true")
                // Mirror di Maven Central per gli artefatti scaricati da Robolectric (solo se configurato, es. in ~/.gradle/gradle.properties).
                providers.gradleProperty("robolectricRepoUrl").orNull?.let { url -> it.systemProperty("robolectric.dependency.repo.url", url) }
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            }
        }
    }
}

dependencies {
    implementation(project(":shared"))

    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Posizione fusa, Activity Recognition Transition API, Geofencing
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // Rilevamento della connessione ad Android Auto (CarConnection)
    implementation("androidx.car.app:app:1.4.0")

    // Mappa OpenStreetMap (tile CARTO), nessuna chiave API
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    // Mappa 3D (inclinazione, edifici in rilievo) su tile vettoriali OpenFreeMap; osmdroid resta come mappa semplice.
    implementation("org.maplibre.gl:android-sdk:11.13.5")

    // Verifica Ed25519 dei pacchetti zone firmati dal backend
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")

    testImplementation(kotlin("test"))
    // Screenshot delle schermate su JVM (Robolectric + Roborazzi): l'ambiente di sviluppo non ha emulatore.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
