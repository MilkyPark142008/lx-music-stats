plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lxstats"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.lxstats"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // 仓库内固定调试密钥：让 GitHub Actions 每次产出的 APK 签名一致，可直接覆盖安装
    signingConfigs {
        create("ci") {
            storeFile = file("debug.keystore")
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("ci")
        }
    }
}

dependencies {
    // Shizuku 一键授权（手机端无线调试，无需电脑）；从 Maven Central 拉取
    implementation("dev.rikka.shizuku:api:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
