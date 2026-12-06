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

import com.deezer.caupain.model.DefaultRepositories
import com.deezer.caupain.plugin.DependenciesUpdateTask
import com.deezer.caupain.policies.StabilityLevelPolicy
import dev.detekt.gradle.extensions.FailOnSeverity

plugins {
  // Android AGP
  // https://developer.android.com/studio/build#top-level
  alias(libs.plugins.android) apply false

  // Fix Android build cache
  // https://github.com/gradle/android-cache-fix-gradle-plugin
  alias(libs.plugins.android.cacheFix) apply false

  // Jetpack Compose Compiler
  // https://android-developers.googleblog.com/2024/04/jetpack-compose-compiler-moving-to-kotlin-repository.html
  alias(libs.plugins.compose.compiler) apply false

  // KSP
  // https://github.com/google/ksp
  alias(libs.plugins.ksp) apply false

  // Spotless
  // https://github.com/diffplug/spotless
  alias(libs.plugins.spotless) apply true

  // Caupain
  // https://github.com/deezer/caupain/blob/main/gradle-plugin/README.md
  alias(libs.plugins.caupain) apply true

  // Detekt
  // https://detekt.dev/docs/gettingstarted/gradle
  alias(libs.plugins.detekt) apply true

  // Compose Hotswan
  // https://hotswan.dev/blog/compose-hotswan-is-free
  alias(libs.plugins.hotswan.compiler) apply false
}

detekt {
  debug = true
  buildUponDefaultConfig = true
  parallel = true
  failOnSeverity = FailOnSeverity.Warning
  config.setFrom(projectDir.absolutePath + "/tools/detekt/config.yml")
}

spotless {
  java {
    target(
        fileTree(projectDir) {
          include("**/*.java")
          exclude("**/build/**", ".git/**", ".gradle/**", "node_modules/**")
        },
    )

    removeUnusedImports()
    trimTrailingWhitespace()
    endWithNewline()
    leadingTabsToSpaces(2)
  }
  kotlin {
    target(
        fileTree(projectDir) {
          include("**/*.kt")
          exclude("**/build/**", ".git/**", ".gradle/**", "node_modules/**")
        },
    )
    ktfmt(libs.versions.ktfmt.get())

    trimTrailingWhitespace()
    endWithNewline()
    leadingTabsToSpaces(2)
  }
  kotlinGradle {
    target("*.gradle.kts")
    ktfmt(libs.versions.ktfmt.get())

    trimTrailingWhitespace()
    endWithNewline()
    leadingTabsToSpaces(2)
  }
}

caupain {
  repositories {
    libraries {
      repository(DefaultRepositories.google)
      repository(DefaultRepositories.mavenCentral)
      repository(DefaultRepositories.gradlePlugins)

      // Jitpack
      repository("https://jitpack.io") {
        include("com.github.pyamsoft.cachify")
        include("com.github.pyamsoft.pydroid")
        include("com.github.pyamsoft")
      }
    }
    plugins {
      repository(DefaultRepositories.gradlePlugins)
      repository(DefaultRepositories.google)
      repository(DefaultRepositories.mavenCentral)
    }
  }
}

// Caupain Version Strategy
tasks.withType<DependenciesUpdateTask>().configureEach {
  // Pick only "stable" versions
  selectIf(StabilityLevelPolicy)
}
