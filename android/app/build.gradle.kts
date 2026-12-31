plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing comes from the environment, so the key never has to be in the repository.
val storePath: String? = System.getenv("OFFBEAT_KEYSTORE")

android {
    namespace = "app.offbeat"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.offbeat"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
    }

    signingConfigs {
        if (storePath != null) create("release") {
            storeFile = file(storePath)
            storePassword = System.getenv("OFFBEAT_KEYSTORE_PASSWORD")
            keyAlias = "offbeat"
            keyPassword = System.getenv("OFFBEAT_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

// The app itself uses nothing but Android and the Kotlin standard library.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
