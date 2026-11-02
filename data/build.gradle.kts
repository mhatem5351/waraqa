plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.waraqa.data"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
    implementation(project(":imaging"))
    implementation(project(":pdf"))
    implementation(project(":ocr"))
    implementation(libs.androidx.core)
    api(libs.coroutines.android)
    testImplementation(libs.junit)
    // The platform's org.json is only a stub in JVM tests.
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
