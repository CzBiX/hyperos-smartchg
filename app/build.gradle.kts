plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.ksp)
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    platform(libs.yukihook.bom).let {
        implementation(it)
        ksp(it)
    }
    implementation(libs.yukihook.core)
    implementation(libs.yukihook.runtime.libxposed)
    ksp(libs.yukihook.compiler)
    compileOnly(libs.libxposed.api)
}
