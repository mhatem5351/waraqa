plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.waraqa.detect"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    androidResources {
        noCompress += listOf("tflite")
    }

    testOptions {
        targetSdk = 37
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
    implementation(project(":imaging"))
    // LiteRT's optional Play model delivery brings WorkManager and background permissions. The model here is bundled.
    implementation(libs.litert) {
        exclude(group = "com.google.android.play")
        exclude(group = "androidx.work")
    }
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
