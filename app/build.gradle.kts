buildscript {
    dependencies {
        // AGP 9 ships built-in Kotlin; pin it to the same version as the compiler plugins.
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Single source of truth for the version: module/module.prop (CI may override through the environment).
val moduleProps = file("../module/module.prop").readLines()
    .filter { "=" in it }
    .associate { it.substringBefore("=") to it.substringAfter("=").trim() }

android {
    namespace = "dev.local.altinvpn"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.local.altinvpn"
        minSdk = 29
        targetSdk = 35
        versionName = (System.getenv("VERSION") ?: moduleProps.getValue("version")).removePrefix("v")
        versionCode = (System.getenv("VERSION_CODE") ?: moduleProps.getValue("versionCode")).toInt()
    }

    // Release APKs stay unsigned here: build.sh signs them with the configured keystore.
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 7)
            }
        }
    }
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.serialization.json)
    implementation(libs.material.kolor)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
