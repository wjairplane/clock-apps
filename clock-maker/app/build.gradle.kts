plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val appVersion = (findProperty("clockmaker.version") as String?) ?: "1.0.0"
val appVersionCode = appVersion.split(".").let { it[0].toInt() * 10000 + it[1].toInt() * 100 + it[2].toInt() }
// Updates only install over the same signing key. Point CLOCKMAKER_KEYSTORE at the release keystore;
// without it the release build falls back to the debug key.
val releaseKeystore = System.getenv("CLOCKMAKER_KEYSTORE")

android {
    namespace = "com.example.clockmaker"
    compileSdk = 34
    defaultConfig { applicationId = "com.example.clockmaker"; minSdk = 24; targetSdk = 34; versionCode = appVersionCode; versionName = appVersion }
    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("CLOCKMAKER_KS_PASS") ?: "android"
            keyAlias = System.getenv("CLOCKMAKER_KS_ALIAS") ?: "androiddebugkey"
            keyPassword = System.getenv("CLOCKMAKER_KEY_PASS") ?: (System.getenv("CLOCKMAKER_KS_PASS") ?: "android")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/**", "META-INF/*.version") } }
}
dependencies {
    implementation(project(":core"))
    // Talks to the phone's own Wireless debugging (adb over TLS) so installs need no system dialog.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
