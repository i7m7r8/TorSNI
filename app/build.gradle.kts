plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}
// Native cores fetched pinned + SHA-256 verified by tools/fetch-cores.sh.
// A release without them would ship a VPN that cannot tunnel: fail loudly.
val requiredCores = listOf("hev-socks5-tunnel.aar")
gradle.taskGraph.whenReady {
  if (allTasks.any { it.name.contains("Release") }) {
    val missing = requiredCores.filter { !file("libs/$it").exists() }
    check(missing.isEmpty()) { "Missing native core(s) $missing in app/libs/. Run tools/fetch-cores.sh first." }
  }
}
android {
  namespace = "io.github.i7m7r8.torsni"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig {
    applicationId = "io.github.i7m7r8.torsni"
    minSdk = 29
    targetSdk = 35
    versionCode = 1
    versionName = "1.0.0"
  }
  // Committed release keystore (base64 in keystore/, decoded by CI).
  // Public by design so every build is installable/updatable;
  // rotate to a private key before any store/public-trust release.
  signingConfigs {
    create("release") {
      storeFile = file("${rootDir}/keystore/torsni-release.jks")
      storeType = "PKCS12"
      storePassword = "torsni"
      keyAlias = "torsni"
      keyPassword = "torsni"
    }
  }
  splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64", "x86"); isUniversalApk = true } }
  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
  buildFeatures { compose = true; buildConfig = true }
  packaging {
    resources { excludes += setOf("META-INF/DEPENDENCIES","META-INF/LICENSE","META-INF/LICENSE.md","META-INF/LICENSE.txt","META-INF/NOTICE","META-INF/NOTICE.md","META-INF/NOTICE.txt","META-INF/versions/9/OSGI-INF/MANIFEST.MF","META-INF/*.SF","META-INF/*.DSA","META-INF/*.RSA") }
    jniLibs { useLegacyPackaging = true }
  }
}
dependencies {
  implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
  implementation(libs.tor.android)
  implementation(libs.ipt.proxy)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.zxing.core)
}
