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
    packaging.resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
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

    if (providers.gradleProperty("avLab").orNull == "true") {
        sourceSets.getByName("androidTest").java.srcDir("src/labTest/java")
        sourceSets.getByName("debug") {
            java.srcDir("src/lab/java")
            manifest.srcFile("src/lab/AndroidManifest.xml")
            assets.srcDir("../.verification/media-assets")
            if (providers.gradleProperty("graniteFixture").orNull == "true") {
                assets.srcDir(if (providers.gradleProperty("miniFixture").orNull=="true") "../.verification/granite/mini" else if (providers.gradleProperty("e5Fixture").orNull=="true") "../.verification/granite/e5" else "../.verification/granite/fixture")
                assets.srcDir("src/lab/semantic")
            }
        }
    }
    buildTypes {
        debug {
            if (providers.gradleProperty("avLab").orNull == "true") {
                applicationIdSuffix = when (providers.gradleProperty("migrationProfile").orNull) {
                    "source" -> ".source.lab"
                    "target" -> ".target.lab"
                    null -> if (providers.gradleProperty("avPeer").orNull == "true") ".lab.peer" else ".lab"
                    else -> error("Unknown lab profile")
                }
            }
        }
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
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.4")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.4")
    implementation("androidx.media3:media3-ui:1.9.4")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("io.coil-kt.coil3:coil-compose-core:3.2.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.85")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestCompileOnly(files(android.sdkDirectory.resolve("platforms/android-${android.compileSdk}/optional/android.test.base.jar")))
}

// Compile the same small Rust ranking module for host tests and packaged Android ABIs.
val discoveryDir = rootProject.file("../rust/animevault_core/android")
fun nativeTask(name: String, platform: String) = tasks.register<Exec>(name) {
    inputs.files(fileTree(discoveryDir) { exclude("target/**") })
    val out = layout.buildDirectory.dir("native/$platform")
    outputs.dir(out)
    environment("ANDROID_HOME", android.sdkDirectory.absolutePath)
    commandLine("bash", discoveryDir.resolve("build.sh"), out.get().asFile, platform)
}
val nativeHost = nativeTask("discoveryHost", "host")
val nativeAndroid = nativeTask("discoveryAndroid", targetAbi ?: "all")
android.sourceSets.getByName("main").jniLibs.srcDir(nativeAndroid)
tasks.withType<Test>().configureEach {
    dependsOn(nativeHost)
    inputs.files(nativeHost)
    systemProperty("java.library.path", layout.buildDirectory.dir("native/host").get().asFile)
}

// AGP resolves jniLibs to directories and can drop the task dependency.
tasks.named("preBuild") { dependsOn(nativeAndroid) }
