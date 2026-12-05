plugins {
    id("com.android.application")
}

android {
    namespace = "it.falleti.ccremote"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.falleti.ccremote"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Uso personale: firma con la chiave di debug per installare l'APK direttamente.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
    }
}
