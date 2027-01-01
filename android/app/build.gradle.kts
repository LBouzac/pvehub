import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// clé de signature : keystore.properties (hors git), voir README.md
val keys = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.lbouzac.pvehub"
    compileSdk { version = release(37) { minorApiLevel = 2 } } // Compose 2026.12 l'exige ; l'app tourne toujours dès Android 8 (minSdk)
    defaultConfig {
        applicationId = "com.lbouzac.pvehub"
        minSdk = 26
        targetSdk = 36
        // numéro du lancement du workflow GitHub : chaque APK publié est plus récent que le précédent
        versionCode = (findProperty("versionCode") ?: "1").toString().toInt()
        versionName = "1.0"
    }
    buildFeatures { compose = true }
    signingConfigs {
        if (keys.isNotEmpty()) create("release") {
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("org.unifiedpush.android:connector:3.3.6")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // org.json d'Android n'existe pas dans les tests sur PC
}
