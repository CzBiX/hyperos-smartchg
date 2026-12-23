plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.hyperos.smartchg"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.hyperos.smartchg"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // Metadata for kotlin-reflect, which is not used.
        resources.excludes += "kotlin/**"
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
}
