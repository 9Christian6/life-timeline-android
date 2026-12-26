plugins {
    id("com.android.application")
}

dependencies {
    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.9.0")
    }
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

android {
    namespace = "io.github.lifetimeline"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.lifetimeline"
        minSdk = 31
        targetSdk = 34
        versionCode = 45
        versionName = "1.8.12"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
