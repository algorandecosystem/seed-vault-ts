import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  id("com.android.library")
  id("com.facebook.react")
  id("org.jetbrains.kotlin.android")
}

fun extInt(name: String): Int? =
  rootProject.extensions.extraProperties
    .takeIf { it.has(name) }
    ?.get(name)
    ?.toString()
    ?.toInt()

react {
  libraryName.set("SeedVaultServiceSpec")
  codegenJavaPackageName.set("com.algorandecosystem.seedvault")
}

android {
  namespace = "com.algorandecosystem.seedvault"

  // seed-vault-sdk declares API 37.2 as its minimum compile SDK.
  val hostCompileSdk = extInt("compileSdkVersion")
  if (hostCompileSdk != null && hostCompileSdk > 37) {
    compileSdkVersion(hostCompileSdk)
  } else {
    compileSdkVersion("android-37.2")
  }

  defaultConfig {
    minSdk = extInt("minSdkVersion") ?: 29
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
    freeCompilerArgs.add("-Xskip-metadata-version-check")
  }
}

dependencies {
  implementation("com.facebook.react:react-android")
  implementation("io.github.michaeltchuangllc.seedvault:seed-vault-sdk:2026.4.0")
  implementation("com.solanamobile:seedvault-wallet-sdk:0.4.0")
}
