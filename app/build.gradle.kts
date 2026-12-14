plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hsm.floatingtranslator"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hsm.floatingtranslator"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "3.1.0"

        vectorDrawables {
            useSupportLibrary = true
        }

        // 경량 빌드 옵션 (선택 사항)
        //   ./gradlew :app:assembleDebug -Parm64Only=true      → arm64-v8a 전용 APK
        //   ./gradlew :app:assembleDebug -PabiFilter=arm64-v8a → 원하는 ABI만 패키징 (쉼표로 여러 개)
        // 옵션을 주지 않으면 ML Kit 네이티브 라이브러리 4개 ABI가 모두 들어갑니다(README §11).
        val abiFilterProp = project.findProperty("abiFilter") as String?
        val arm64OnlyProp = project.findProperty("arm64Only")?.toString()?.toBoolean() == true
        val selectedAbis: List<String> = when {
            !abiFilterProp.isNullOrBlank() ->
                abiFilterProp.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            arm64OnlyProp -> listOf("arm64-v8a")
            else -> emptyList()
        }
        if (selectedAbis.isNotEmpty()) {
            ndk {
                abiFilters += selectedAbis
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            // 로그(logcat)에 쓰는 android.util.Log 호출이 JVM 테스트에서 예외를 내지 않게 기본값을 돌려준다.
            isReturnDefaultValues = true
            // 순수 로직(ScreenTextFilter·ReadPacer·ScreenshotBudget·BitmapMemory·온라인 번역 묶음)을 JVM에서 시험합니다.
            all { test -> test.testLogging { events("passed", "failed", "skipped") } }
        }
    }
}

dependencies {
    // AndroidX / Material 3 UI
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.material:material:1.12.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // await() for Play Services / ML Kit Task results
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // ML Kit on-device text recognition (bundled models, works offline)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")

    // ML Kit on-device translation
    implementation("com.google.mlkit:translate:17.0.3")

    // JVM 단위 테스트
    testImplementation("junit:junit:4.13.2")
    // 안드로이드의 org.json 은 JVM 테스트에서 스텁이라, 실제 파서로 응답 파싱을 검증합니다.
    testImplementation("org.json:json:20231013")
}
