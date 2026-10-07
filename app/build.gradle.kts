import java.util.Properties
import java.io.FileInputStream
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
    // Google Play: new apps and updates must target Android 16 (API 36) since 31 Aug 2026
    compileSdk = 36

    defaultConfig {
        applicationId = "com.festivosespana.app"
        minSdk = 26
        targetSdk = 36
        // GitHub Actions: every build gets a higher versionCode, so Google Play accepts each new .aab
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = if (runNumber != null) runNumber + 1 else 1
        versionName = if (runNumber != null) "1.$runNumber" else "1.0"
    }

    signingConfigs {
        // Fixed test key kept in the project: every GitHub build of the test APK has the same signature,
        // so a new build installs over the old one (the default debug key is new on every build machine).
        getByName("debug") {
            storeFile = file("festivos-test.keystore")
            storePassword = "festivostest"
            keyAlias = "festivostest"
            keyPassword = "festivostest"
        }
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
            // R8: removes unused code and obfuscates the Kotlin classes (rules for the JS bridge in proguard-rules.pro)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        // "qa" = exactly the release build (R8 included), signed with the test key: the APK to try on a phone
        create("qa") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
}
