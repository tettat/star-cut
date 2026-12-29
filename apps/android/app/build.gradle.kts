plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    kotlin("plugin.serialization")
}

fun starCutStrProp(name: String, default: String): String {
    val raw = (project.findProperty(name) as? String)?.trim()
    return raw ?: default
}

fun escapeBuildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.starcut.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.starcut.app"
        minSdk = 30
        targetSdk = 35
        versionCode = 7
        versionName = "0.1.6"

        buildConfigField(
            "String",
            "STARCUT_CHANNEL",
            escapeBuildConfigString(starCutStrProp("STARCUT_CHANNEL", "opensource"))
        )
        buildConfigField(
            "String",
            "STARCUT_TELEMETRY_ENDPOINT",
            escapeBuildConfigString(starCutStrProp("STARCUT_TELEMETRY_ENDPOINT", ""))
        )
        buildConfigField(
            "String",
            "STARCUT_DIAGNOSTICS_ENDPOINT",
            escapeBuildConfigString(starCutStrProp("STARCUT_DIAGNOSTICS_ENDPOINT", ""))
        )
        buildConfigField(
            "String",
            "STARCUT_UPDATE_MANIFEST_URL",
            escapeBuildConfigString(starCutStrProp("STARCUT_UPDATE_MANIFEST_URL", ""))
        )
        buildConfigField(
            "String",
            "STARCUT_UPDATE_CERT_SHA256",
            escapeBuildConfigString(starCutStrProp("STARCUT_UPDATE_CERT_SHA256", ""))
        )
        buildConfigField(
            "String",
            "STARCUT_DOWNLOAD_URL",
            escapeBuildConfigString(
                starCutStrProp("STARCUT_DOWNLOAD_URL", "https://github.com/tettat/star-cut/releases")
            )
        )
        buildConfigField(
            "String",
            "STARCUT_DOWNLOAD_HOST_LABEL",
            escapeBuildConfigString(starCutStrProp("STARCUT_DOWNLOAD_HOST_LABEL", "github.com/"))
        )
        buildConfigField(
            "String",
            "STARCUT_DOWNLOAD_SLUG_LABEL",
            escapeBuildConfigString(starCutStrProp("STARCUT_DOWNLOAD_SLUG_LABEL", "tettat/star-cut"))
        )

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.android.material:material:1.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.github.dburckh:AndroidLibRaw:2.0.7")

    testImplementation("junit:junit:4.13.2")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
