import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Non-secret default baked into the build. It can also be changed in the app's Settings screen.
// Set it as a GitHub repository *variable* (not a secret): TRACKCATCH_BACKEND_URL.
// No recognition key or Google client secret ever goes in the APK; they live on the backend.
fun cfg(name: String): String =
    (System.getenv(name) ?: (project.findProperty(name) as String?) ?: "").trim()

android {
    namespace = "com.trackcatch.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.trackcatch.app"
        minSdk = 29
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        val backend = cfg("TRACKCATCH_BACKEND_URL").ifBlank { "https://kjlmxqibspcevbolopmx.supabase.co/functions/v1/trackcatch" }
        buildConfigField("String", "DEFAULT_BACKEND_URL", "\"$backend\"")
    }

    // One permanent key so every build installs as an update over the last one.
    val keystorePath = System.getenv("SIGNING_KEYSTORE")
    val keystorePassword = System.getenv("SIGNING_PASSWORD")
    val hasReleaseKey = !keystorePath.isNullOrBlank() && file(keystorePath).exists() && !keystorePassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseKey) {
            create("permanent") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = "trackcatch"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("permanent")
            else signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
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

// Framework-only app: no AndroidX/Material dependencies are needed.
dependencies {
}
