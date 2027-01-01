import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use(::load) }

android {
    namespace = "com.runner.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.hamaraman.runner"
        minSdk = 26
        targetSdk = 36
        versionCode = 44
        versionName = "1.0.10"
        resValue("string", "admob_native_id", "ca-app-pub-3940256099942544/2247696110")
    }

    // full = 정식 앱(네이버 지도). nomap = 지도 없는 별도 앱(군 복무자 등 지도 앱 제한 환경). GPS 기록은 둘 다 그대로.
    // AdMob ID는 앱마다 따로: full은 admobAppId/admobNativeId, nomap은 admobAppIdNomap/admobNativeIdNomap. 없으면 테스트 ID.
    flavorDimensions += "map"
    productFlavors {
        create("full") {
            dimension = "map"
            buildConfigField("boolean", "HAS_MAP", "true")
            // 네이버 지도 Client ID는 local.properties의 naverMapClientId (커밋 금지). 없으면 지도만 인증 실패로 안 뜬다.
            manifestPlaceholders["naverMapClientId"] = localProps.getProperty("naverMapClientId", "")
            manifestPlaceholders["admobAppId"] = localProps.getProperty("admobAppId", "ca-app-pub-3940256099942544~3347511713")
        }
        create("nomap") {
            dimension = "map"
            applicationIdSuffix = ".nomap"
            buildConfigField("boolean", "HAS_MAP", "false")
            manifestPlaceholders["admobAppId"] = localProps.getProperty("admobAppIdNomap", "ca-app-pub-3940256099942544~3347511713")
        }
    }

    // 서명 키는 local.properties의 releaseStoreFile 등 (커밋 금지). 없으면 unsigned로 빌드된다.
    val releaseSigning = localProps.getProperty("releaseStoreFile")?.let { path ->
        signingConfigs.create("release") {
            storeFile = file(path)
            storePassword = localProps.getProperty("releaseStorePassword")
            keyAlias = localProps.getProperty("releaseKeyAlias")
            keyPassword = localProps.getProperty("releaseKeyPassword")
        }
    }

    buildTypes {
        // 디버그는 다른 앱으로 설치돼 정식 앱(과 기록)을 지우지 않고 나란히 시험할 수 있다
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = releaseSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // 네이티브 라이브러리(libnavermap.so) 크래시를 Play Console에서 읽을 수 있게 심볼을 함께 올린다
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// 실 네이티브 광고 ID는 릴리스에서만. 디버그는 테스트 광고 — 내 광고 클릭으로 계정 정지 방지.
androidComponents {
    onVariants(selector().withBuildType("release")) { v ->
        val key = if (v.flavorName == "nomap") "admobNativeIdNomap" else "admobNativeId"
        localProps.getProperty(key)?.let { v.resValues.put(v.makeResValueKey("string", "admob_native_id"), com.android.build.api.variant.ResValue(it)) }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.play.services.location)
    "fullImplementation"(libs.naver.map)
    implementation(libs.play.services.ads)
    implementation(libs.ump)
    implementation(libs.health.connect)
    // 삼성 헬스 Data SDK (Maven에 없어 aar 직접 포함). Gson·parcelize 런타임은 SDK가 쓴다
    implementation(files("libs/samsung-health-data-api-1.1.0.aar"))
    implementation(libs.gson)
    implementation(libs.kotlin.parcelize.runtime)
    implementation(libs.play.app.update)
    implementation(libs.play.review)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
}
