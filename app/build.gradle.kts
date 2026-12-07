plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shunp.vitmobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.shunp.vitmobile"
        minSdk = 26
        // targetSdk = 30 (Android 11)。理由は2つ:
        //  1) Android 13+ のサイドロードアプリに対する Accessibility 制限を回避（<=31 が条件）
        //  2) Android 12 の「他アプリ上の ACTION_OUTSIDE 座標を隠す」制限を避け、
        //     起動ゾーンの位置判定に座標を使えるようにする（2026-08-12）
        targetSdk = 30
        versionCode = 140
        versionName = "0.9.102"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "vitmobile"
            keyPassword = "android"
        }
        // Release 署名は環境変数から（GitHub Actions で base64 デコードされた release.keystore を期待）
        // ローカルでは ~/.gradle/gradle.properties に同等のキーを置く運用も可
        create("release") {
            val storeFilePath = System.getenv("STORE_FILE")
            if (storeFilePath != null) {
                storeFile = file(storeFilePath)
                storePassword = System.getenv("STORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    // Kuromoji の2つの jar に同じ説明ファイルが入っていて、まとめる時にぶつかる（中身は使わない）
    packaging {
        resources.excludes += setOf("META-INF/CONTRIBUTORS.md", "META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // STORE_FILE が設定されてる時のみ release 署名を使う
            if (System.getenv("STORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        aidl = true
        buildConfig = true
        viewBinding = true
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    // 日本語の読み（漢字→カタカナ）。「カタカナで」と辞書の読み合わせに使う（PC 版の Sudachi の代わり。2026-11-06）
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
