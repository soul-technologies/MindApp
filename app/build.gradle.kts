plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.soultechnologies.soulmind"
    compileSdk = 34
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.soultechnologies.soulmate"
        minSdk = 29
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
        // arm64 only for real builds. The design-proof emulator on CI is x86_64, so it passes
        // -Pabis=x86_64 and gets a throwaway build it can actually install.
        ndk { abiFilters += (project.findProperty("abis") as String? ?: "arm64-v8a").split(",") }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    signingConfigs {
        create("release") {
            // The keystore and its password come from the build environment (GitHub secrets).
            // They are never committed: a public keystore lets anyone sign an update Android accepts.
            val ks = rootProject.file("signing/mind.jks")
            val pass = System.getenv("SIGNING_STORE_PASS")
            if (ks.exists() && !pass.isNullOrBlank()) {
                storeFile = ks
                storePassword = pass
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "mind"
                keyPassword = pass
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
            pickFirsts += listOf("**/libc++_shared.so")
        }
    }
    androidResources { noCompress += "onnx" }
}

dependencies {
    // sherpa-onnx 2.0.4 (Apache-2.0) runs the Supertonic 3 voice on-device.
    // The AAR is fetched by the build workflow into app/libs; it is not committed.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // The chat list recycles its views; a conversation of hundreds of messages no longer builds
    // one view per message on the main thread.
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // ONNX Runtime runs tiny-voca's own ONNX graph.
    // No separate ONNX Runtime: tiny-voca runs on the runtime sherpa-onnx already ships, so the
    // APK carries exactly one libonnxruntime.so and no two wrappers fight over a symbol version.

    // The front end is tested against the model's Python reference, in the build itself.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
