import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val versionPropsFile = File(rootDir, "version.properties")
val versionProps = Properties().apply {
    if (versionPropsFile.isFile) {
        versionPropsFile.inputStream().use { load(it) }
    }
}
val rootVersionFile = File(rootDir.parentFile, "VERSION")
val resolvedVersionName = System.getenv("NOTYPE_VERSION_NAME")?.takeIf { it.isNotBlank() }
    ?: (if (rootVersionFile.isFile) rootVersionFile.readText().trim() else null)?.takeIf { it.isNotBlank() }
    ?: versionProps.getProperty("VERSION_NAME", "1.0.0").trim()

fun computeMonotonicVersionCode(versionName: String, baseCode: Int): Int {
    val clean = versionName.substringBefore("-").substringBefore("+")
    val parts = clean.split(".").map { it.toIntOrNull() ?: 0 }
    val semVerCode = parts.getOrElse(0) { 1 } * 10000 +
        parts.getOrElse(1) { 0 } * 100 +
        parts.getOrElse(2) { 0 }
    return maxOf(baseCode, semVerCode)
}

val resolvedVersionCode = System.getenv("NOTYPE_VERSION_CODE")?.toIntOrNull()
    ?: computeMonotonicVersionCode(
        resolvedVersionName,
        versionProps.getProperty("VERSION_CODE", "10000").toIntOrNull() ?: 10000
    )

android {
    namespace = "com.ikykalok.notype"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.ikykalok.notype"
        minSdk = 26
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = File(projectDir, "src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = System.getenv("KEYSTORE_FILE")?.trim().orEmpty()
            val ksPass = System.getenv("KEYSTORE_PASSWORD")?.trim().orEmpty()
            val kAlias = System.getenv("KEY_ALIAS")?.trim().orEmpty()
            val kPass = System.getenv("KEY_PASSWORD")?.trim().orEmpty()
            if (ksFile.isNotEmpty() && File(ksFile).isFile) {
                storeFile = File(ksFile)
                storePassword = ksPass
                keyAlias = kAlias
                keyPassword = kPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning?.storeFile != null) {
                signingConfig = releaseSigning
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.security.crypto)
    implementation(libs.google.material)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.org.json)
}
