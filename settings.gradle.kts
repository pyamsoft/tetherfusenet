/*
 * Copyright 2026 pyamsoft
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

pluginManagement {
  repositories {
    mavenLocal()
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins {
  val isDevelopmentIDE: Boolean = (System.getenv("PYAMSOFT_DEVELOPMENT_IDE").orEmpty() == "1")

  // A plugin for easy JDK management
  // You can configure the JDK in "Build, Execution" -> "Build Tools" -> "Gradle" -> (Advanced)
  // Pick Adoptium/Temurin
  // FDroid builds do NOT want this enabled, but on our local machine we DO want this
  // This environment variable is set by our "flatpak launcher script"
  // and can be updated via bin/toolchain-sync
  //
  // We should regularly update as JVM releases happen.
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" apply isDevelopmentIDE

  // Hotswan Compose Hot-Reloading
  //
  // com.skydoves.compose.hotswan.interpreter.runtime.InterpreterInternalError: INVOKEDYNAMIC not yet implemented (unknown BSM (java/lang/runtime/SwitchBootstraps.typeSwitch (callsite typeSwitch(Ljava/lang/Object;I)I)); not in the supported set)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.notImplemented(StackInterpreter.kt:3377)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.invokeDynamic(StackInterpreter.kt:2607)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.step(StackInterpreter.kt:1052)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpretInner(StackInterpreter.kt:776)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.tryNativeOrInterpret(StackInterpreter.kt:686)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpret(StackInterpreter.kt:662)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.invokeStatic(StackInterpreter.kt:2542)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.step(StackInterpreter.kt:1051)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpretInner(StackInterpreter.kt:776)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.tryNativeOrInterpret(StackInterpreter.kt:686)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpret(StackInterpreter.kt:662)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.invokeStatic(StackInterpreter.kt:2542)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.step(StackInterpreter.kt:1051)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpretInner(StackInterpreter.kt:776)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.tryNativeOrInterpret(StackInterpreter.kt:686)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.interpret(StackInterpreter.kt:653)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter.lambdaImplDispatcher$lambda$0(StackInterpreter.kt:2651)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.StackInterpreter$$ExternalSyntheticLambda6.dispatch(D8$$SyntheticClass:0)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.InterpreterLambda.synthesize$lambda$1(InterpreterLambda.kt:103)
  //   at com.skydoves.compose.hotswan.interpreter.runtime.InterpreterLambda$$ExternalSyntheticLambda0.invoke(D8$$SyntheticClass:0)
  //   at java.lang.reflect.Proxy.invoke(Proxy.java:1009)
  //   at $Proxy16.invoke(Unknown Source)
  //
  // id("com.github.skydoves.compose.hotswan.settings") version "2.4.1" apply isDevelopmentIDE
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

  repositories {
    mavenLocal()
    google()
    mavenCentral()
    gradlePluginPortal()

    // Jitpack
    maven {
      setUrl("https://jitpack.io")
      content {
        includeGroup("com.github.pyamsoft.cachify")
        includeGroup("com.github.pyamsoft.pydroid")
        includeGroup("com.github.pyamsoft")
      }
    }
  }
}

gradle.lifecycle.beforeProject {
  tasks.withType<JavaCompile>().configureEach {
    // More lint warnings surface
    options.compilerArgs.add("-Xlint:unchecked")
    options.compilerArgs.add("-Xlint:deprecation")
    options.isDeprecation = true

    // Fork for faster performance
    // https://docs.gradle.org/current/userguide/performance.html#run_compiler_as_separate_process
    options.isFork = true
  }

  // Optimize tests
  tasks.withType<Test>().configureEach {
    // Run tests in parallel
    // https://docs.gradle.org/current/userguide/performance.html#run_tests_in_parallel
    maxParallelForks = Runtime.getRuntime().availableProcessors() / 2

    // Disable report generation, we don't care
    // https://docs.gradle.org/current/userguide/performance.html#disable_test_reports
    reports.html.required.set(false)
    reports.junitXml.required.set(false)

    // More heap for faster tests
    // Otherwise we will randomly OOM and fail
    maxHeapSize = "6g"

    // Required by Robolectric 4.17+ on JDK 17+ for ApplicationSharedMemory emulation
    // which reflects into jdk.internal.access.SharedSecrets (see robolectric/robolectric#11434).
    jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
  }
}

rootProject.name = "TetherFuseNet"

include(":app")

include(":behavior")

include(":connections")

include(":core")

include(":info")

include(":main")

include(":networktest")

include(":server")

include(":service")

include(":settings")

include(":status")

include(":tile")

include(":ui")
