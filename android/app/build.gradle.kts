import java.util.Properties
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Pin the production release key. Test deployments can override it at build time.
val updateReleasePublicKey = providers.gradleProperty("animeVaultUpdatePublicKeyHex")
    .orElse(providers.environmentVariable("ANIMEVAULT_UPDATE_PUBLIC_KEY_HEX"))
    .getOrElse("0550b2ec262a359a705d5fb449bb7b606eb3fbaa061f7f312350b762abea2e78")
require(updateReleasePublicKey.matches(Regex("[0-9a-fA-F]{64}"))) {
    "The AVU1 release public key must have 64 hexadecimal characters."
}
val targetAbi = providers.gradleProperty("animeVaultAbi").orNull
require(targetAbi == null || targetAbi in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
    "animeVaultAbi must be an ABI supported by the universal APK."
}

val localProperties = Properties().apply {
    val propertiesFile = rootProject.file("local.properties")
    if (propertiesFile.isFile) {
        propertiesFile.inputStream().use { load(it) }
    }
}
val releaseStorePath = localProperties.getProperty("animeVaultReleaseStoreFile")
val releaseStorePassword = localProperties.getProperty("animeVaultReleaseStorePassword")
val releaseKeyAlias = localProperties.getProperty("animeVaultReleaseKeyAlias")
val releaseKeyPassword = localProperties.getProperty("animeVaultReleaseKeyPassword")
val releaseSigningProperties = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val hasReleaseSigning = releaseSigningProperties.any { it != null }
require(!hasReleaseSigning || releaseSigningProperties.none { it.isNullOrBlank() }) {
    "Set all four animeVaultRelease signing properties in local.properties."
}

android {
    namespace = "pl.jankonkol.animevault"
    compileSdk = 35

    defaultConfig {
        applicationId = "pl.jankonkol.animevault"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.6.4"
        val legacyOrigin = localProperties.getProperty("animeVaultLegacyOrigin", "")
        val secureHost = localProperties.getProperty("animeVaultSecureHubHost", "")
        require(legacyOrigin.matches(Regex("[0-9.:]*")) && secureHost.matches(Regex("[a-z0-9.-]*")))
        buildConfigField("String", "LEGACY_HUB_ORIGIN", "\"$legacyOrigin\"")
        buildConfigField("String", "SECURE_HUB_HOST", "\"$secureHost\"")
        buildConfigField("String", "UPDATE_RELEASE_PUBLIC_KEY_HEX", "\"$updateReleasePublicKey\"")
        if (targetAbi != null) ndk.abiFilters.add(targetAbi)
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                enableV2Signing = true
                enableV3Signing = true
                storeFile = rootProject.file(requireNotNull(releaseStorePath))
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    jvmToolchain(21)
}

// Only JVM unit tests use the JDK's loopback HTTP server.
tasks.withType<KotlinCompile>().configureEach {
    if (name.endsWith("UnitTestKotlin")) {
        compilerOptions {
            noJdk.set(false)
            freeCompilerArgs.add("-Xadd-modules=jdk.httpserver")
        }
    }
}

// Rerun the loopback tests when either Rust peer or its dependency lock changes.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/test/rust"))
    for (crate in listOf("animevault_core", "animevault_hub")) {
        inputs.files(rootProject.fileTree("../rust/$crate") {
            include("Cargo.toml", "Cargo.lock", "src/**")
        })
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.85")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestCompileOnly(files(android.sdkDirectory.resolve("platforms/android-${android.compileSdk}/optional/android.test.base.jar")))
}
