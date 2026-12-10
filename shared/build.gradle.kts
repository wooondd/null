plugins {
    kotlin("multiplatform")
}

kotlin {
    // JVM target: usato per i test in CI e dal backend (Ktor) che condivide il dominio.
    jvm()

    // Target iOS: compilabili solo su macOS con Xcode. Abilitare con -PenableIos=true.
    if (providers.gradleProperty("enableIos").orNull == "true") {
        listOf(iosArm64(), iosSimulatorArm64()).forEach {
            it.binaries.framework { baseName = "SmartParkingCore" }
        }
    }
    // Target Android: richiede l'Android Gradle Plugin (repository Google Maven);
    // il modulo commonMain è puro Kotlin e viene consumato da :androidApp.

    sourceSets {
        all { languageSettings.optIn("kotlin.uuid.ExperimentalUuidApi") }
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
        }
    }
}
