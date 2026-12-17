import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// PVVNL keys are read from pvvnl.properties (git-ignored) at build time.
val pvvnl = Properties().apply {
    val f = rootProject.file("pvvnl.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun secret(name: String): String {
    val v = pvvnl.getProperty(name) ?: System.getenv(name.replace('.', '_').uppercase()) ?: ""
    return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
    namespace = "io.kimbal.pvvnlfota"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.kimbal.pvvnlfota"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "PVVNL_PASSWORD", secret("pvvnl.password"))
        buildConfigField("String", "PVVNL_SYSTEM_TITLE", secret("pvvnl.systemTitle"))
        buildConfigField("String", "PVVNL_BLOCK_CIPHER_KEY", secret("pvvnl.blockCipherKey"))
        buildConfigField("String", "PVVNL_AUTHENTICATION_KEY", secret("pvvnl.authenticationKey"))
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key until a Kimbal release key is set up.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("roborazzi.test.record", System.getProperty("roborazzi.test.record") ?: "false") }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
        }
    }
}


dependencies {
    // Gurux DLMS/COSEM client and Android USB serial media (GPLv2, internal use)
    implementation("org.gurux:gurux.dlms:4.0.103")
    implementation("org.gurux:gurux.serial.android:3.0.7")
    implementation("org.gurux:gurux.common.android:3.0.8")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.20.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Screenshot tests of the UI (no device needed): ./gradlew testDebugUnitTest -Droborazzi.test.record=true
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.82.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
