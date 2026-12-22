plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.goodmorning.alarm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.goodmorning.alarm"
        minSdk = 29
        targetSdk = 35
        // 版本号规则：versionCode = 主*10000 + 次*100 + 修订（2.3.0 → 20300）
        // ⚠️ 改动时须同步 Constants.APP_VERSION（设置页「关于」展示的版本号）。
        versionCode = 20300
        versionName = "2.3.0"
    }

    buildTypes {
        release {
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
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // 本地单元测试（QA）：
    // RssFeedParser 等源码内部调用 android.util.Log，JVM 单测中默认会抛
    // "not mocked" 异常，这里放宽为返回默认值（0 / null）。
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    // AndroidX 基础
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose（BOM 统一版本）
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // 导航
    implementation(libs.androidx.navigation.compose)

    // Room（KSP 编译）
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // DataStore Preferences
    implementation(libs.androidx.datastore.preferences)

    // Media3 / ExoPlayer
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.common)
    // androidx.media：MediaSessionCompat + MediaStyle 通知（锁屏媒体大卡）
    implementation("androidx.media:media:1.7.0")

    // WebView 文档起始脚本注入（本机直抓：JS hook 读 XHR/fetch 响应，浏览器自己发请求）
    implementation("androidx.webkit:webkit:1.12.1")

    // 网络
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    // 协程
    implementation(libs.kotlinx.coroutines.android)

    // 本地单元测试（QA：SelectionPolicy / TimeUtils / RssFeedParser / Constants）
    testImplementation(libs.junit)
}
