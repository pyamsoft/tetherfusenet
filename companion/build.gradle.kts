import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  id(libs.plugins.android.application.get().pluginId)
  alias(libs.plugins.compose.compiler)
}

android {
  namespace = "com.pyamsoft.tetherfi.companion"
  compileSdk = libs.versions.compileSdk.get().toInt()
  compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
  defaultConfig {
    applicationId = "com.pyamsoft.tetherfi.companion"
    minSdk = libs.versions.minSdk.get().toInt()
    targetSdk = libs.versions.targetSdk.get().toInt()
    versionCode = 2
    versionName = "1.1"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
    isCoreLibraryDesugaringEnabled = true
  }
  buildFeatures { compose = true }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_21 } }

dependencies {
  coreLibraryDesugaring(libs.android.desugar)
  implementation(project(":wireguard"))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.compose)
  implementation(libs.compose.material3)
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:${libs.versions.coroutines.get()}")
  testImplementation(libs.junit)
}
