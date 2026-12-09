plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.mediarenamer.app"
    compileSdk = 35
    defaultConfig { applicationId = "com.mediarenamer.app"; minSdk = 26; targetSdk = 35; versionCode = 4; versionName = "0.1.0-alpha.3"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // Release signing comes ONLY from the environment (never committed). If any variable is
    // missing, the release build is left unsigned rather than falling back to the debug key.
    val ksFile = System.getenv("MEDIARENAMER_KEYSTORE_FILE")
    val ksPass = System.getenv("MEDIARENAMER_KEYSTORE_PASSWORD")
    val keyAlias = System.getenv("MEDIARENAMER_KEY_ALIAS")
    val keyPass = System.getenv("MEDIARENAMER_KEY_PASSWORD")
    val releaseSigned = listOf(ksFile, ksPass, keyAlias, keyPass).all { !it.isNullOrBlank() }
    signingConfigs {
        if (releaseSigned) create("release") {
            storeFile = file(ksFile!!); storePassword = ksPass; this.keyAlias = keyAlias; keyPassword = keyPass
        }
    }
    buildTypes {
        release { if (releaseSigned) signingConfig = signingConfigs.getByName("release") }
    }
}
dependencies { testImplementation("junit:junit:4.13.2"); testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1") }
