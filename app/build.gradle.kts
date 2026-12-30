plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Windows limits path length, so builds can go to a short folder: -PoutDir=C:/nc
val outDir = providers.gradleProperty("outDir").orNull
if (outDir != null) layout.buildDirectory = file(outDir)

// signing.properties and netcheck.keystore stay on this PC. Updates need the same key.
val signingFile = rootProject.file("signing.properties")

android {
    signingConfigs {
        if (signingFile.exists()) create("release") {
            val secret = signingFile.readText().substringAfter("password=").trim()
            storeFile = rootProject.file("netcheck.keystore")
            storePassword = secret
            keyAlias = "netcheck"
            keyPassword = secret
        }
    }
    buildTypes { release {
        signingConfig = signingConfigs.findByName("release")
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    } }
    namespace = "org.netcheck.app"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "org.netcheck.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 17
        versionName = "1.7"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true }
    // libnettail.so is 38 MB for both CPU types, and 14 MB compressed.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    externalNativeBuild { cmake { path = file("CMakeLists.txt"); version = "3.22.1"; if (outDir != null) buildStagingDirectory = file("$outDir/cxx") } }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.navigation:navigation-compose:2.10.1")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.46")
    implementation("com.googlecode.libphonenumber:geocoder:3.46")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
