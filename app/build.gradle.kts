plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/* 서명 키: GitHub Secrets(SORI_KEYSTORE_B64 · SORI_KS_PASS)가 있으면 그 키로 서명 → 업데이트를 지우지 않고 덮어 설치할 수 있다.
   없으면 디버그 키(빌드할 때마다 바뀜 → 업데이트 때 앱을 지웠다 다시 설치해야 함) */
val ksPath: String? = System.getenv("SORI_KEYSTORE")
val runNo: Int = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.coverfo.sori"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.coverfo.sori"
        minSdk = 26
        /* v27 구글 플레이: 새 앱·업데이트는 Android 16(API 36) 이상을 대상으로 해야 올라간다 (2026-08-31부터).
           컴파일 SDK 는 35 그대로 (지금 빌드 도구 AGP 8.7.3 과 맞게) — 대상 숫자만 36 */
        targetSdk = 36
        versionCode = runNo
        versionName = "1.0.$runNo"
        /* 음성 인식(Vosk)·JNA 의 기기용 파일은 요즘 폰(ARM)용만 넣어 설치 파일을 작게 */
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildFeatures { buildConfig = true }

    /* v4: 한 코드에서 두 가지 설치 파일
       · full  (APK — coverfo.com/app 에서 나눠 줌): 설치된 모든 앱을 말로 열 수 있음
       · store (구글 플레이 AAB): 플레이 정책에 맞춰 정해 둔 앱 목록만 열 수 있음 */
    flavorDimensions += "dist"
    productFlavors {
        create("full") {
            dimension = "dist"
            buildConfigField("boolean", "STORE", "false")
        }
        create("store") {
            dimension = "dist"
            buildConfigField("boolean", "STORE", "true")
        }
    }

    signingConfigs {
        create("sori") {
            if (ksPath != null) {
                storeFile = file(ksPath)
                storePassword = System.getenv("SORI_KS_PASS")
                keyAlias = "sori"
                keyPassword = System.getenv("SORI_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksPath != null) signingConfigs.getByName("sori") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.kakao.sdk:v2-navi:2.20.6")          // 카카오내비 바로 안내 (카카오 공식 Android SDK · Kotlin 2.0 과 맞는 버전)
    implementation("androidx.browser:browser:1.8.0")         // Google 로그인을 크롬 창(Custom Tab)에서
    /* ① 이름 부르기: 폰 안에서만 도는 음성 인식 Vosk (Apache 2.0) — 공식 예제(vosk-android-demo)와 같은 버전 */
    /* v49 APK판(full)만 — 구글 플레이판(store)은 '이름 부르면 시작'을 빼서 이 엔진을 넣지 않는다 (src/store/.../WakeWord.kt 는 빈 껍데기) */
    "fullImplementation"("net.java.dev.jna:jna:5.18.1@aar")
    "fullImplementation"("com.alphacephei:vosk-android:0.3.75@aar")
    /* v65 🛒 구글 플레이판(store)만: 구글 플레이 결제 (Play Billing 8 — 2027-08-31 까지 새 업데이트에 쓸 수 있는 버전) */
    "storeImplementation"("com.android.billingclient:billing:8.0.0")
    /* v26 🎙 WebRTC (coverfo 웹과 같은 연결 · 브라우저와 같은 마이크 처리) — Google WebRTC 를 그대로 묶어 배포하는 Stream 판 (Apache 2.0 · 패키지 org.webrtc) */
    implementation("io.getstream:stream-webrtc-android:1.3.9")
}
