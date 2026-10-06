import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Reads signing info either from a local keystore.properties file (for local builds
// in Android Studio) or from environment variables (used by the GitHub Actions workflow).
val keystoreProps = Properties()
val keystorePropsFile = rootProject.file("keystore.properties")
if (keystorePropsFile.exists()) {
    keystoreProps.load(FileInputStream(keystorePropsFile))
}
fun cfg(key: String, envKey: String): String =
    (keystoreProps.getProperty(key) ?: System.getenv(envKey) ?: "")

android {
    namespace = "com.festivosespana.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.festivosespana.app"
        minSdk = 26
        targetSdk = 34
        // GitHub Actions: every build gets a higher versionCode, so Google Play accepts each new .aab
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = if (runNumber != null) runNumber + 1 else 1
        versionName = if (runNumber != null) "1.$runNumber" else "1.0"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = cfg("storeFile", "KEYSTORE_PATH")
            if (storeFilePath.isNotEmpty()) {
                storeFile = file(storeFilePath)
                storePassword = cfg("storePassword", "KEYSTORE_PASSWORD")
                keyAlias = cfg("keyAlias", "KEY_ALIAS")
                keyPassword = cfg("keyPassword", "KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
}
