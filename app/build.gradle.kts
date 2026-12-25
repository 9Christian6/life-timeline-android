plugins {
    id("com.android.application")
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

android {
    namespace = "io.github.lifetimeline"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.lifetimeline"
        minSdk = 31
        targetSdk = 34
        versionCode = 9
        versionName = "1.4.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
