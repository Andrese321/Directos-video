plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cortesdirectos"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cortesdirectos"
        minSdk = 29 // Android 10
        targetSdk = 34
        // GitHub sube este número en cada versión, para que Android acepte la actualización.
        val numero = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = numero
        versionName = "0.$numero"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Firma de pruebas fija: con la misma firma siempre, la app se actualiza sin desinstalar.
        // No es secreta (la clave es la estándar de Android). No sirve para Google Play.
        getByName("debug") { storeFile = rootProject.file("debug.keystore") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
