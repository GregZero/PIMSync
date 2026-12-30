plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.pimsync.prototype"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Signature fixe : la CI décode la clé stockée dans les secrets du dépôt et transmet
    // son chemin et son mot de passe. Toutes les APK publiées sont alors signées pareil,
    // ce qui permet de les installer par-dessus la précédente. Sans ces variables
    // (compilation locale, pull request d'un fork), la clé debug habituelle est utilisée.
    signingConfigs {
        getByName("debug") {
            val keystorePath = System.getenv("PIMSYNC_KEYSTORE_PATH")
            val keystorePassword = System.getenv("PIMSYNC_KEYSTORE_PASSWORD")
            if (!keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank() && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = "pimsync"
                keyPassword = keystorePassword
            }
        }
    }

    defaultConfig {
        applicationId = "fr.pimsync.prototype"
        minSdk = 23
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // GitHub Actions run numbers make each published build uniquely identifiable.
        // Local builds keep a usable development version when this variable is absent.
        val githubRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        val githubRunAttempt = System.getenv("GITHUB_RUN_ATTEMPT")?.toIntOrNull() ?: 1
        versionCode = githubRunNumber?.let { it * 100 + githubRunAttempt } ?: 1
        versionName = githubRunNumber?.let { "0.3.$it" } ?: "0.3.0"
    }
}

dependencies {
    implementation(project(":engine"))
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Archives .zip chiffrées en AES-256 (absent de Java et d’Android).
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    testImplementation("junit:junit:4.13.2")
    // org.json est fourni par Android ; les tests JVM ont besoin d’une vraie implémentation.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
