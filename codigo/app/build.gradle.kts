import java.util.Properties

plugins {
    id("com.android.application")
}

// La firma del APK (para poder instalar versiones nuevas encima). No va en el código.
val firma = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.cataratas.camerascde"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cataratas.camerascde"
        // Android 7: sirve también para TV Box viejos
        minSdk = 24
        targetSdk = 36
        versionCode = 11
        versionName = "1.6.0"
    }

    signingConfigs {
        if (!firma.isEmpty) {
            create("release") {
                storeFile = rootProject.file(firma.getProperty("storeFile"))
                storePassword = firma.getProperty("storePassword")
                keyAlias = firma.getProperty("keyAlias")
                keyPassword = firma.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (!firma.isEmpty) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Sin librerías: solo lo que trae Android. La app queda chica y liviana para el TV Box.
dependencies {
}
