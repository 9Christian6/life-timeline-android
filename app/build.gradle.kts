plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.lifetimeline"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.lifetimeline"
        minSdk = 31
        targetSdk = 34
        versionCode = 8
        versionName = "1.4.3"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
