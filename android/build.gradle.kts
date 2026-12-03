plugins { id("com.android.application") version "8.7.3" }

android {
    namespace = "com.lbouzac.pvehub"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.lbouzac.pvehub"
        minSdk = 26
        targetSdk = 34 // 35 impose l'affichage sous la barre d'état, que la page web ne gère pas
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.0"
    }
    signingConfigs {
        create("release") {
            // clé fixe (secrets GitHub) : sans elle, chaque build aurait une signature différente et ne s'installerait pas par-dessus
            System.getenv("KEYSTORE_FILE")?.let {
                storeFile = file(it)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "pvehub"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName(if (System.getenv("KEYSTORE_FILE") != null) "release" else "debug")
        }
    }
}

dependencies { testImplementation("junit:junit:4.13.2") }
