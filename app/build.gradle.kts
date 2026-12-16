plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.soultechnologies.soulmind"
    compileSdk = 34
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.soultechnologies.soulmind"
        minSdk = 29
        targetSdk = 34
        versionCode = 25
        versionName = "0.9.1"
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    signingConfigs {
        create("release") {
            val ks = rootProject.file("signing/mind.jks")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "REDACTED"
                keyAlias = "mind"
                keyPassword = "REDACTED"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // sherpa-onnx and onnxruntime-android both ship an ONNX Runtime library; keep one.
            pickFirsts += listOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so", "**/libc++_shared.so")
        }
    }
    androidResources { noCompress += "onnx" }
}

dependencies {
    // sherpa-onnx 2.0.4 (Apache-2.0) runs the Supertonic 3 voice on-device.
    // The AAR is fetched by the build workflow into app/libs; it is not committed.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // ONNX Runtime runs tiny-voca's own ONNX graph.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // The front end is tested against the model's Python reference, in the build itself.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
