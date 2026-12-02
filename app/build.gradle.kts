import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val familyServerUrl = providers.gradleProperty("familyServerUrl")
    .orElse(providers.environmentVariable("FAMILY_SERVER_URL")).getOrElse("").trim().trimEnd('/')
if (familyServerUrl.isNotEmpty()) {
    val address = URI(familyServerUrl)
    require(address.scheme == "https" && address.host != null && address.rawUserInfo == null &&
        address.rawQuery == null && address.rawFragment == null && address.path.isNullOrEmpty()) {
        "FAMILY_SERVER_URL must be an HTTPS origin without a path, credentials, query or fragment"
    }
}

android {
    namespace = "family.guard"
    compileSdk = 35
    defaultConfig {
        applicationId = "family.guard"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$familyServerUrl\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.github.webrtc-sdk:android:125.6422.07")
    testImplementation("junit:junit:4.13.2")
}
