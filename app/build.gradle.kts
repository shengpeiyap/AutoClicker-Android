plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.shengpeiyap.autoclicker"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.shengpeiyap.autoclicker"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    // The key and its password are never in the repository; build-release.ps1 provides them.
    val keystore = System.getenv("AUTOCLICKER_KEYSTORE")
    if (keystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("AUTOCLICKER_KEY_PASSWORD")
                keyAlias = "autoclicker"
                keyPassword = System.getenv("AUTOCLICKER_KEY_PASSWORD")
            }
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
}
