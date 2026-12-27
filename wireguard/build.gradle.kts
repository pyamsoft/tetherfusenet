import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins { alias(libs.plugins.android) }

android {
  namespace = "com.pyamsoft.tetherfi.wireguard"
  compileSdk = libs.versions.compileSdk.get().toInt()
  compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
  ndkVersion = "28.2.13676358"
  defaultConfig {
    minSdk = libs.versions.minSdk.get().toInt()
    consumerProguardFiles("consumer-rules.pro")
  }
}

abstract class BuildWireGuard @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
  @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: DirectoryProperty

  @get:Internal abstract val ndkDirectory: DirectoryProperty
  @get:Input abstract val ndkVersion: Property<String>
  @get:Input abstract val minSdk: Property<Int>
  @get:OutputDirectory abstract val libraries: DirectoryProperty

  @TaskAction
  fun build() {
    val os = System.getProperty("os.name").lowercase()
    val (host, suffix) = when {
      os.startsWith("windows") -> "windows-x86_64" to ".exe"
      os.startsWith("mac") -> "darwin-x86_64" to ""
      os.startsWith("linux") -> "linux-x86_64" to ""
      else -> error("No Android NDK toolchain for $os")
    }
    val clang = ndkDirectory.file("toolchains/llvm/prebuilt/$host/bin/clang$suffix").get().asFile
    val abiTargets = mapOf(
        "arm64-v8a" to ("arm64" to "aarch64-linux-android"),
        "armeabi-v7a" to ("arm" to "armv7a-linux-androideabi"),
        "x86_64" to ("amd64" to "x86_64-linux-android"),
        "x86" to ("386" to "i686-linux-android"),
    )
    val output = libraries.get().asFile
    for ((abi, toolchain) in abiTargets) {
      val (arch, triple) = toolchain
      val target = "--target=$triple${minSdk.get()}"
      val library = output.resolve("$abi/libtetherfuse_wireguard.so")
      library.parentFile.mkdirs()
      exec.exec {
        workingDir(sources.get().asFile)
        environment("GOOS", "android")
        environment("GOARCH", arch)
        environment("CGO_ENABLED", "1")
        environment("CC", "\"${clang.invariantSeparatorsPath}\"")
        environment("CGO_CFLAGS", target)
        environment("CGO_LDFLAGS", "$target -Wl,-z,max-page-size=16384")
        commandLine("go", "build", "-mod=readonly", "-trimpath", "-buildmode=c-shared", "-o", library.absolutePath, ".")
      }
      library.resolveSibling("libtetherfuse_wireguard.h").delete()
    }
  }
}

val buildWireGuard = tasks.register<BuildWireGuard>("buildWireGuard") {
  sources.set(layout.projectDirectory.dir("native"))
  ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
  ndkVersion.set(android.ndkVersion)
  minSdk.set(libs.versions.minSdk.get().toInt())
  libraries.set(layout.buildDirectory.dir("generated/wireguard/jniLibs"))
}

androidComponents.onVariants { variant ->
  variant.sources.jniLibs?.addGeneratedSourceDirectory(buildWireGuard, BuildWireGuard::libraries)
}

dependencies {
  implementation("org.bouncycastle:bcprov-jdk18on:1.87")
  testImplementation(libs.junit)
}
