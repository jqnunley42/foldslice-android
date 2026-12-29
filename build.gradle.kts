import com.diffplug.gradle.spotless.SpotlessExtension
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.spotless)
}

val ktlintVersion = libs.versions.ktlint.get()
val ktlintEditorConfigOverrides =
    mapOf(
        "indent_size" to "4",
        "continuation_indent_size" to "4",
        "max_line_length" to "140",
        "ktlint_function_naming_ignore_when_annotated_with" to "Composable",
    )

allprojects {
    val isolated = providers.gradleProperty("isolatedBuildSuffix").orNull
    if (!isolated.isNullOrBlank()) {
        layout.buildDirectory.set(project.file("build-$isolated"))
    }
}

spotless {
    kotlin {
        target("buildSrc/src/**/*.kt")
        targetExclude("**/build/**", "**/build-*/**")
        ktlint(ktlintVersion)
            .setEditorConfigPath(rootProject.file(".editorconfig"))
            .editorConfigOverride(ktlintEditorConfigOverrides)
    }
    kotlinGradle {
        target("*.kts", "buildSrc/*.kts")
        targetExclude("**/build/**", "**/build-*/**")
        ktlint(ktlintVersion)
            .setEditorConfigPath(rootProject.file(".editorconfig"))
            .editorConfigOverride(ktlintEditorConfigOverrides)
    }
}

subprojects {
    apply(plugin = "com.diffplug.spotless")
    apply(plugin = "io.gitlab.arturbosch.detekt")

    configure<SpotlessExtension> {
        kotlin {
            target("src/**/*.kt")
            targetExclude("build/**", "build-*/**")
            ktlint(ktlintVersion)
                .setEditorConfigPath(rootProject.file(".editorconfig"))
                .editorConfigOverride(ktlintEditorConfigOverrides)
        }
        kotlinGradle {
            target("*.kts")
            targetExclude("build/**", "build-*/**")
            ktlint(ktlintVersion)
                .setEditorConfigPath(rootProject.file(".editorconfig"))
                .editorConfigOverride(ktlintEditorConfigOverrides)
        }
    }

    configure<DetektExtension> {
        buildUponDefaultConfig = true
        allRules = false
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        source.setFrom("src/main/kotlin", "src/test/kotlin")
        parallel = true
    }

    tasks.withType<Detekt>().configureEach {
        jvmTarget = "21"
        reports {
            html.required.set(true)
            xml.required.set(true)
            txt.required.set(false)
            sarif.required.set(false)
            md.required.set(false)
        }
    }

    plugins.withId("org.jetbrains.kotlin.jvm") {
        tasks.register("testDebugUnitTest") {
            group = "verification"
            description = "Runs JVM unit tests alongside Android debug unit tests."
            dependsOn(tasks.named("test"))
        }
    }
}
