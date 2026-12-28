plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
}

android {
    namespace = "subflow.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "subflow.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "0.3.0"
    }

    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes += "lib/x86_64/liblitertlm_jni.so"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
}

kotlin { jvmToolchain(17) }

tasks.withType<Test>().configureEach {
    providers.gradleProperty("liveSubtitleFixtures").orNull?.let { directory ->
        inputs.dir(directory)
        systemProperty("subflow.liveSubtitleFixtures", directory)
    }
}

dependencies {
    implementation("org.tukaani:xz:1.10")
    testImplementation("junit:junit:4.13.2")
    implementation("dev.ffmpegkit-maintained:llama-android:0.1.1")
    implementation(project(":translation-android"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.work:work-runtime:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
}
