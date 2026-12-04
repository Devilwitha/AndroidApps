import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bollshii.droidagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bollshii.droidagent"
        minSdk = 26
        targetSdk = 35
        // CI builds count up with the workflow run number so every release installs as an update.
        val ciBuild = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = ciBuild ?: 1
        versionName = "1.0" + (ciBuild?.let { ".$it" } ?: "")
        // Read-only GitHub token for the in-app updater: GitHub secret UPDATE_TOKEN, injected by CI only (never in git).
        // Stored reversed + Base64 so it is not a plain token string in the APK.
        val updateToken = System.getenv("UPDATE_TOKEN").orEmpty().trim()
        resValue("string", "update_token_enc", Base64.getEncoder().encodeToString(updateToken.reversed().toByteArray()))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing: locally from keystore.properties (not in git), in CI from environment variables
    // (GitHub secrets). Without either, the debug key is used.
    val keystoreProps = Properties().apply {
        // Shared by all apps of the repo: <repo>/keystore.properties (not in git)
        val f = rootProject.file("../keystore.properties")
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
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    // In-app updater from the GitHub releases, shared by all apps of the repo.
    sourceSets["main"].java.srcDir("../../Shared/updater")
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/INDEX.LIST", "META-INF/*.kotlin_module", "META-INF/versions/9/previous-compilation-data.bin"
            )
            pickFirsts += setOf("META-INF/versions/9/module-info.class")
        }
    }
}

// Every release build is copied to <repo>/Build/DroidAgent.apk (all apps of this repo collect there).
val exportApk by tasks.registering(Copy::class) {
    from(layout.buildDirectory.dir("outputs/apk/release"))
    include("*.apk")
    rename { "DroidAgent.apk" }
    into(rootProject.layout.projectDirectory.dir("../Build"))
}
afterEvaluate {
    tasks.named("assembleRelease") { finalizedBy(exportApk) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.anthropic:anthropic-java:3.14.0")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")

    // Local JVM tests (bridge, stream parser): real org.json instead of the Android stubs
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
