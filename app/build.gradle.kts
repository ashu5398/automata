import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release key never lives in the repository. It comes from keystore.properties (untracked)
// or, on a build server, from AUTOMATA_* environment variables. With neither, release builds
// still work and come out unsigned.
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(name: String, env: String): String? =
    keystoreProps.getProperty(name) ?: System.getenv(env)

val releaseStoreFile = signingValue("storeFile", "AUTOMATA_STORE_FILE")

android {
    namespace = "com.automata"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.automata"
        // 30: AccessibilityService.takeScreenshot, ACTION_IME_ENTER, TYPE_ACCESSIBILITY_OVERLAY polish.
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Usage counts are off unless a key is given, and only release builds are given one.
        buildConfigField("String", "POSTHOG_KEY", "\"\"")
        buildConfigField("String", "POSTHOG_HOST", "\"${signingValue("posthogHost", "AUTOMATA_POSTHOG_HOST") ?: "https://us.i.posthog.com"}\"")
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = signingValue("storePassword", "AUTOMATA_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "AUTOMATA_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "AUTOMATA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            buildConfigField("String", "POSTHOG_KEY", "\"${signingValue("posthogKey", "AUTOMATA_POSTHOG_KEY") ?: ""}\"")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
