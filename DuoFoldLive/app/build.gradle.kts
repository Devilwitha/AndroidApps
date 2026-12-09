import java.util.Base64
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
android {
 namespace = "org.duofold.live"
 compileSdk = 36
 defaultConfig {
  manifestPlaceholders["appLabel"]="Duo Fold Live"; applicationId = "org.duofold.live"; minSdk = 34; targetSdk = 36
  // CI (Devilwitha/AndroidApps): DUO_VERSION_CODE = 1400 + workflow run number, so every build installs as an
  // update and the in-app updater finds it (release tag duofoldlive-v3.6.0.<versionCode>). Local builds: 1369.
  val ciCode = System.getenv("DUO_VERSION_CODE")?.toIntOrNull()
  versionCode = ciCode ?: 1369
  versionName = "3.6.0-reconstructed" + (ciCode?.let { ".$it" } ?: "-pipfix")
  // Read-only GitHub token for the in-app updater (secret UPDATE_TOKEN, CI only; the repo is public, so it is optional).
  resValue("string", "update_token_enc", Base64.getEncoder().encodeToString(System.getenv("UPDATE_TOKEN").orEmpty().trim().reversed().toByteArray()))
 }
 flavorDimensions += "distribution"
 productFlavors {
  create("github") { dimension="distribution"; buildConfigField("boolean","IS_PLAY","false") }
  create("play") { dimension="distribution"; buildConfigField("boolean","IS_PLAY","true") }
 }
 val releaseKey = System.getenv("DUO_KEYSTORE")
 signingConfigs { if (releaseKey != null) create("standalone") {
  storeFile=file(releaseKey); storePassword=System.getenv("DUO_STORE_PASSWORD")
  keyAlias=System.getenv("DUO_KEY_ALIAS"); keyPassword=System.getenv("DUO_KEY_PASSWORD")
 } }
 buildTypes { getByName("debug") { applicationIdSuffix=".test"; versionNameSuffix="-local"; manifestPlaceholders["appLabel"]="Duo Fold Live Test" }; getByName("release") { isMinifyEnabled=false; isShrinkResources=false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")); if (releaseKey != null) signingConfig=signingConfigs.getByName("standalone") } }
 buildFeatures { compose=true; buildConfig=true }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget="17" }
 // In-app updater from the GitHub releases of Devilwitha/AndroidApps, shared by all apps of the repo.
 sourceSets["main"].java.srcDir("../../Shared/updater")
}
val wallpaperStubs by tasks.registering(JavaCompile::class) {
 source(rootProject.fileTree("wallpaper-stubs") { include("**/*.java") })
 classpath = files(android.bootClasspath)
 destinationDirectory.set(layout.buildDirectory.dir("wallpaper-stubs"))
 sourceCompatibility = "17"
 targetCompatibility = "17"
}
val wallpaperStubJar by tasks.registering(Jar::class) {
 dependsOn(wallpaperStubs)
 from(wallpaperStubs.map { it.destinationDirectory })
 archiveFileName.set("wallpaper-framework-stubs.jar")
 destinationDirectory.set(layout.buildDirectory.dir("compile-only"))
}
dependencies {
 implementation("com.github.topjohnwu.libsu:service:6.0.0")
 compileOnly(files(wallpaperStubJar))
 implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
 implementation(fileTree("libs") { include("*.jar") })
 implementation("androidx.window:window:1.5.1")
 implementation("androidx.profileinstaller:profileinstaller:1.4.1")
 implementation(platform("androidx.compose:compose-bom:2025.06.01"))
 implementation("androidx.activity:activity-compose:1.10.1")
 implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
 implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
 implementation("androidx.compose.ui:ui")
 implementation("androidx.compose.foundation:foundation")
 implementation("androidx.compose.material3:material3")
 implementation("androidx.core:core-ktx:1.15.0")
 testImplementation("junit:junit:4.13.2")
}
