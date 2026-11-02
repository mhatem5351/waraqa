plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.waraqa.ocr"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    // Debuggable processes run Kotlin far slower, so `-Pwaraqa.testBuildType=release` measures realistic latency.
    providers.gradleProperty("waraqa.testBuildType").orNull?.let { testBuildType = it }

    androidResources {
        noCompress += listOf("ort")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        // Reduced-ops ONNX Runtime built from source. See README.md.
        getByName("main").jniLibs.directories.add(providers.gradleProperty("waraqa.ortJni").getOrElse("libs/jni"))
        // Metrics shared between the JVM parity test and the on-device test.
        getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")
    }

    testOptions {
        unitTests.all {
            it.maxHeapSize = "2g"
            it.testLogging.showStandardStreams = true
            System.getProperty("waraqa.pages")?.let { pages -> it.systemProperty("waraqa.pages", pages) }
        }
    }
}

dependencies {
    api(project(":core"))
    implementation(files("libs/onnxruntime-1.31.1.jar"))
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.onnxruntime.jvm)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
