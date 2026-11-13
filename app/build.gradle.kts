import com.github.jk1.license.filter.LicenseBundleNormalizer

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.license.report)
}

android {
    // Placeholder identity: the product name is still an open question in
    // docs/phase1-plan.md. The applicationId can't change once published.
    namespace = "com.vk3tr.piroauto"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vk3tr.piroauto"
        minSdk = 29 // Android 10: MediaCodec's Opus encoder
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        buildConfig = true
    }
}

dependencies {
    implementation(project(":protocol"))

    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}

// Fails the build on any runtime dependency whose licence isn't in
// config/allowed-licenses.json (Apache-2.0, MIT, BSD). See the Licensing
// section of docs/phase1-plan.md: no GPL, LGPL or AGPL code in the client.
licenseReport {
    configurations = arrayOf("releaseRuntimeClasspath")
    allowedLicensesFile = rootProject.file("config/allowed-licenses.json")
    filters = arrayOf(LicenseBundleNormalizer())
}

tasks.named("check") { dependsOn("checkLicense") }
