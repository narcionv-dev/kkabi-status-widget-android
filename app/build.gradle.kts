plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kkabi.statuswidget"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kkabi.statuswidget"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-skeleton"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

dependencies {
    // 순수 Kotlin + Android 프레임워크만 쓴다(Compose·AndroidX 금지) — APK를 가볍게 유지.
    testImplementation("junit:junit:4.13.2")
    // Android 단위 테스트의 org.json 스텁 대신 실제 구현을 쓴다(파서 테스트용).
    testImplementation("org.json:json:20240303")
}
