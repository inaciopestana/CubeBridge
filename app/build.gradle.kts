plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.homedroid.cubebridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.homedroid.cubebridge"
        minSdk = 26
        targetSdk = 29 // Android 10 (S9): sem restrições novas de background/foreground
        // Sempre maior a cada build do GitHub Actions, para o Android aceitar instalar por cima.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt() + 100
        versionName = "0.2"
    }

    // Chave de assinatura FIXA: todo APK assinado com ela instala por cima do anterior
    // sem desinstalar (e sem perder as configurações).
    signingConfigs {
        create("fixed") {
            storeFile = file("cubebridge.keystore")
            storePassword = "cubebridge"
            keyAlias = "cubebridge"
            keyPassword = "cubebridge"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
