import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 正式签名配置：优先 local.properties（已被 .gitignore 忽略），其次环境变量。
// 密钥库与密码不要提交到仓库；未配置时回退 debug 签名并打印警告（仅限本地开发）。
val signingProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(key: String): String? =
    (signingProps.getProperty(key) ?: System.getenv(key))?.trim()?.takeIf { it.isNotEmpty() }

android {
    namespace = "com.xingbang.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xingbang.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 33
        versionName = "0.13.1"

        // GitHub 账号登录（设备码流程）所需的 OAuth App Client ID。Client ID 不是密钥，
        // 但必须与本 App 对应的 OAuth App 一致；可由 local.properties / 环境变量注入，
        // 未注入时用户仍可在「我的 → 账号设置」里自行填写。
        val oauthClientId = signingValue("XINGBANG_GITHUB_CLIENT_ID") ?: ""
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"$oauthClientId\"")
    }

    signingConfigs {
        create("release") {
            val storePath = signingValue("XINGBANG_STORE_FILE")
            if (storePath != null) {
                storeFile = rootProject.file(storePath)
                storePassword = signingValue("XINGBANG_STORE_PASSWORD")
                keyAlias = signingValue("XINGBANG_KEY_ALIAS")
                keyPassword = signingValue("XINGBANG_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val hasReleaseSigning = signingValue("XINGBANG_STORE_FILE") != null
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                project.logger.warn("XINGBANG: 未配置正式签名（XINGBANG_STORE_FILE），release 包将使用 debug 签名，请勿用于正式发布")
                signingConfigs.getByName("debug")
            }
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
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
