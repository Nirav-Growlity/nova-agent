plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.nova.agent"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.nova.agent"
        minSdk = 33
        targetSdk = 37
        versionCode = 9
        versionName = "0.7.0"
        // The Nord 6 (and every phone Nova targets) is arm64. Dropping the other ABIs keeps the
        // native libraries of sherpa-onnx and ONNX Runtime from tripling the APK.
        // For an emulator on a PC: ./gradlew assembleDebug -PnovaAbi=x86_64
        ndk { abiFilters += providers.gradleProperty("novaAbi").getOrElse("arm64-v8a") }
    }

    buildTypes {
        release {
            // Minify is off for now. If you turn it on, proguard-rules.pro already carries the
            // keep rules the Anthropic SDK (Jackson + Kotlin reflection) and sherpa-onnx (JNI) need.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // sherpa-onnx's JNI library links ONNX Runtime directly; its C / C++ API libraries
            // (≈8 MB) are only for native callers.
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
        resources {
            // The Anthropic SDK drags in Jackson, OkHttp, Kotlin reflect, swagger and
            // jsonschema-generator jars, several of which ship clashing META-INF files.
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/module-info.class",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/FastDoubleParser-*",
                "META-INF/native-image/**",
                "META-INF/io.netty.versions.properties",
                "module-info.class",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.lucide.icons)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.anthropic.java)
    implementation(libs.sherpa.onnx)
    // Reads the words in a screenshot on the phone, so the policy sees a drawn "Pay" button.
    implementation(libs.mlkit.text.recognition)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

