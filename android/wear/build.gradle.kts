import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val repoRoot = rootProject.projectDir.parentFile
val appDir = File(rootProject.projectDir, "app")
val generatedAssetsDir = layout.buildDirectory.dir("wear_brickemupy_assets")

// Bundle two lightweight iconic starter games so the Wear OS app works standalone too;
// all other ROMs + states sync seamlessly from the paired Android phone over Wearable ChannelClient.
// Also include Tama-Go & Tamagotchi Friends SVG icon/background overlays for crisp standalone LCD rendering.
val syncWearStarterAssets by tasks.registering(Sync::class) {
    into(generatedAssetsDir)
    from(File(repoRoot, "assets")) {
        into("starter_bricks")
        include(
            "E23PlusMarkII96in1.brick", "E23PlusMarkII96in1.svg", "E23PlusMarkII96in1.bin", "E23PlusMarkII96in1.srom",
            "Keychain55in1.brick", "Keychain55in1.svg", "Keychain55in1.bin", "Keychain55in1.srom"
        )
    }
    from(File(repoRoot, "assets")) {
        into("bricks")
        include(
            "shells/Tamagotchi_TamaGo_Icons_1to1.svg",
            "shells/Tamagotchi_Friends_Icons_1to1.svg",
            "shells/Tamagotchi_Friends_Icon_Background.svg"
        )
    }
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String, defaultVal: String = ""): String {
    return keystoreProps.getProperty(propKey)
        ?: System.getenv(envKey)
        ?: defaultVal
}

android {
    namespace = "com.brickemupy.wear"
    compileSdk = 36

    defaultConfig {
        // MUST match :app applicationId so Wearable Data Layer & companion auto-install link seamlessly
        applicationId = "com.brickemupy.android"
        minSdk = 28
        targetSdk = 34
        versionCode = 33
        versionName = "3.6.7"
    }

    signingConfigs {
        create("release") {
            val storePath = signingProp("storeFile", "BRICKEMU_KEYSTORE_PATH", "signing/brickemupy-release.jks")
            val resolvedFile = rootProject.file(storePath)
            if (resolvedFile.exists()) {
                storeFile = resolvedFile
                storePassword = signingProp("storePassword", "BRICKEMU_KEYSTORE_PASSWORD", "brickemupy2026")
                keyAlias = signingProp("keyAlias", "BRICKEMU_KEY_ALIAS", "brickemupy")
                keyPassword = signingProp("keyPassword", "BRICKEMU_KEY_PASSWORD", "brickemupy2026")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relSigning = signingConfigs.getByName("release")
            signingConfig = if (relSigning.storeFile != null) relSigning else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedAssetsDir)
            java.srcDirs(
                "src/main/java",
                File(appDir, "src/main/java/com/brickemupy/android/cores"),
                File(appDir, "src/main/java/com/brickemupy/android/emulation"),
                File(appDir, "src/main/java/com/brickemupy/android/model"),
                File(appDir, "src/main/java/com/brickemupy/android/renderer")
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

tasks.named("preBuild") {
    dependsOn(syncWearStarterAssets)
}

tasks.configureEach {
    if (name.contains("Assets", ignoreCase = true) && name != "syncWearStarterAssets") {
        dependsOn(syncWearStarterAssets)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")

    implementation("androidx.wear.compose:compose-material3:1.5.6")
    implementation("androidx.wear.compose:compose-foundation:1.5.6")
    implementation("androidx.wear:wear:1.3.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")

    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("com.caverock:androidsvg-aar:1.4")
}
