import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val signingPropsFile: File? = generateSequence(rootDir) { it.parentFile }
    .map { File(it, ".tools/a2h-signing/signing.properties") }
    .firstOrNull { it.isFile }

// Parse line-by-line (NOT java.util.Properties.load) so raw Windows backslashes in storeFile are preserved verbatim!
val releaseSigningProps: Map<String, String>? = signingPropsFile?.let { file ->
    file.readLines(Charsets.UTF_8)
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
        .associate { line ->
            val idx = line.indexOf('=')
            line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
}

android {
    namespace = "io.github.bbbomb0.a2hhook"
    compileSdk {
        version = release(37) {
            minorApiLevel = 0
        }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.bbbomb0.a2hhook"
        minSdk = 33
        targetSdk = 35
        versionCode = 3000
        versionName = "3.0.0"
        buildConfigField("String", "BUILD_ID", "\"3000-v3-hybrid-dsp\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    androidResources {
        localeFilters += listOf("zh", "zh-rCN", "en")
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (releaseSigningProps != null && signingPropsFile != null) {
            create("release") {
                val ksRaw = releaseSigningProps["storeFile"].orEmpty()
                val ksCandidate = File(ksRaw)
                storeFile = if (ksCandidate.isAbsolute) ksCandidate else File(signingPropsFile.parentFile, ksRaw)
                storePassword = releaseSigningProps["storePassword"].orEmpty()
                keyAlias = releaseSigningProps["keyAlias"].orEmpty()
                keyPassword = releaseSigningProps["keyPassword"].orEmpty()
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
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

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (releaseSigningProps != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        resources.excludes += setOf(
            "META-INF/AL2.0",
            "META-INF/LGPL2.1",
            "META-INF/DEPENDENCIES",
            "META-INF/*.kotlin_module",
            "META-INF/*.version",
            "META-INF/version-control-info.textproto",
            "META-INF/androidx.*",
            "META-INF/androidx/**",
            "META-INF/org/**",
            "DebugProbesKt.bin",
            "kotlin/**",
            "kotlin-tooling-metadata.json",
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        allWarningsAsErrors = true
    }
}

composeCompiler {
    includeComposeMappingFile.set(false)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.runtime:runtime")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-nav-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-shader-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-squircle-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-core-android:0.9.4")

    testImplementation("junit:junit:4.13.2")
}
