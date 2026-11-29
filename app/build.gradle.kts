import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

// 签名配置只放在 local.properties（已被 .gitignore 忽略），不硬编码进仓库。
// 缺少这些项时 release 走未签名流程，方便 CI/他人克隆后仍能构建 debug。
val signingProps = Properties().apply {
  val f = rootProject.file("local.properties")
  if (f.exists()) f.inputStream().use { load(it) }
}

// 版本号单一事实源：根目录 version.properties（tools/bump_version.py 负责递增）
// 读不到时用兜底值，保证别人 clone 下来也能直接构建
val versionProps = Properties().apply {
  val f = rootProject.file("version.properties")
  if (f.exists()) f.inputStream().use { load(it) }
}
val appVersionCode = versionProps.getProperty("versionCode")?.trim()?.toIntOrNull() ?: 1
val appVersionName = versionProps.getProperty("versionName")?.trim().orEmpty().ifBlank { "1.0.0" }

android {
  namespace = "com.wgaham.fndanmaku"
  compileSdk = 37
  defaultConfig {
    applicationId = "com.wgaham.fndanmaku"
    // minSdk 26（Android 8.0）：HW+ 零拷贝硬解（mpv hwdec=mediacodec / aimagereader）
    // 依赖 AImageReader_newWithUsage 与 AHardwareBuffer，两者都是 API 26 才有的 NDK 符号。
    // 24 也能跑（会静默退到 mediacodec-copy），但用户手上设备都在 8.0+，直接钉死 26。
    minSdk = 26
    targetSdk = 35
    versionCode = appVersionCode
    versionName = appVersionName
    // 设置页「关于」显示用（buildConfig 关了，走 resValue）。
    // 只显示 versionName——versionCode 是给系统判新旧用的，用户看了没意义（2026-11-03 用户要求）
    resValue("string", "app_version", appVersionName)

    // 只发 arm64，APK 少带一半 so
    ndk {
      abiFilters += listOf("arm64-v8a")
    }
  }

  signingConfigs {
    create("release") {
      // storeFile 支持绝对路径，或相对项目根目录的相对路径
      val storePath = signingProps.getProperty("storeFile")
      if (!storePath.isNullOrBlank()) {
        storeFile = rootProject.file(storePath)
        storePassword = signingProps.getProperty("storePassword")
        keyAlias = signingProps.getProperty("keyAlias")
        keyPassword = signingProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    debug {
      // 2026-11-03：debug 用独立包名 + 独立显示名，和 release 共存
      // （签名不同，同包名覆盖安装会报 INSTALL_FAILED_UPDATE_INCOMPATIBLE）
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-debug"
      // 显示名走 app/src/debug/res/values/strings.xml 的资源覆盖，不在这里 resValue
    }
    release {
      // 2026-11-29 开启：加 material-icons-extended 后未用的图标全部进包（+10MB），
      // 靠 R8 裁掉。mpv 是 JNI，靠 app/proguard-rules.pro 里的整包 keep 保住。
      // 开混淆后必须重跑一轮全链路回归（登录/浏览/详情/播放/弹幕/设置）。
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
    // resValue 要显式打开（AGP 9 默认关闭），设置页「关于」的版本号靠它注入
    resValues = true
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // 图标库（2026-11-29 用户同意放宽"不加依赖"红线）：已看标记用 Icons.Filled.Check。
  // 这个制品很大（上千个图标类），但 release 已开 R8（isMinifyEnabled=true），未用到的会被裁掉；
  // debug 包不受影响，仍会全量进包（APK 约 +10MB，只在开发机上）。
  implementation(libs.androidx.compose.material.icons.extended)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // 网络 / 序列化（DEVELOPMENT.md §2）
  implementation(libs.retrofit)
  implementation(libs.retrofit.kotlinx.serialization)
  implementation(libs.okhttp)
  implementation(libs.kotlinx.serialization.json)

  // 图片
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)

  // 键值存储
  implementation(libs.androidx.datastore.preferences)

  // 播放内核
  implementation(libs.mpv.android)
}
