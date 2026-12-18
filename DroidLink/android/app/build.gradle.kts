import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bollshii.droidlink"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bollshii.droidlink"
        minSdk = 30
        targetSdk = 35
        // CI builds count up with the workflow run number so every release installs as an update.
        val ciBuild = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = ciBuild ?: 1
        versionName = "1.0" + (ciBuild?.let { ".$it" } ?: "")
        // Read-only GitHub token for the in-app updater: GitHub secret UPDATE_TOKEN, injected by CI only (never in git).
        // Stored reversed + Base64 so it is not a plain token string in the APK.
        val updateToken = System.getenv("UPDATE_TOKEN").orEmpty().trim()
        resValue("string", "update_token_enc", Base64.getEncoder().encodeToString(updateToken.reversed().toByteArray()))
        // Native parts of Conscrypt (TLS for the own adbd): phones (64 and 32 bit) and the x86_64 emulator of the CI test.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Release signing: locally from <repo>/keystore.properties (not in git), in CI from environment
    // variables (GitHub secrets, shared with DroidAgent). Without either, the debug key is used.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("../../keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun signingValue(prop: String, env: String): String? =
        System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)
    val releaseStoreFile = signingValue("storeFile", "DROIDAGENT_KEYSTORE_FILE")

    signingConfigs {
        if (releaseStoreFile != null && file(releaseStoreFile).exists()) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingValue("storePassword", "DROIDAGENT_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "DROIDAGENT_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "DROIDAGENT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    // In-app updater from the GitHub releases, shared by all apps of the repo.
    sourceSets["main"].java.srcDir("../../../Shared/updater")
}

// Every release build is copied to <repo>/Build/DroidLink.apk.
val exportApk by tasks.registering(Copy::class) {
    from(layout.buildDirectory.dir("outputs/apk/release"))
    include("*.apk")
    rename { "DroidLink.apk" }
    into(rootProject.layout.projectDirectory.dir("../../Build"))
}
afterEvaluate {
    tasks.named("assembleRelease") { finalizedBy(exportApk) }
}

dependencies {
    // Shizuku (Apache-2.0): input as the shell user (keyboard, controller) when Shizuku runs on the phone.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Remote access: the app connects to the phone's own adbd (pairing with wireless debugging, "adb tcpip").
    // libadb-android (GPL-3.0-or-later OR Apache-2.0, used under Apache-2.0); it brings spake2-android (LGPL-3.0)
    // and BouncyCastle. Conscrypt (Apache-2.0) provides TLS 1.3 and the exported keying material for the pairing.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")

    testImplementation("junit:junit:4.13.2")
}
