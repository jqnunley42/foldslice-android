import com.foldslice.buildgate.ApkPageAlignmentVerifier
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePathEnv = providers.environmentVariable("SIGNING_KEYSTORE_PATH").orNull
val keystorePasswordEnv = providers.environmentVariable("SIGNING_KEYSTORE_PASSWORD").orNull
val keyAliasEnv = providers.environmentVariable("SIGNING_KEY_ALIAS").orNull
val keyPasswordEnv = providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull
val hasReleaseSigningEnv =
    !keystorePathEnv.isNullOrBlank() &&
        !keystorePasswordEnv.isNullOrBlank() &&
        !keyAliasEnv.isNullOrBlank() &&
        !keyPasswordEnv.isNullOrBlank() &&
        file(keystorePathEnv).isFile

android {
    namespace = "com.foldslice.app"
    compileSdk =
        libs.versions.compileSdk
            .get()
            .toInt()

    defaultConfig {
        applicationId = "com.foldslice.app"
        minSdk =
            libs.versions.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.targetSdk
                .get()
                .toInt()
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (hasReleaseSigningEnv) {
            create("release") {
                storeFile = file(requireNotNull(keystorePathEnv))
                storePassword = requireNotNull(keystorePasswordEnv)
                keyAlias = requireNotNull(keyAliasEnv)
                keyPassword = requireNotNull(keyPasswordEnv)
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigningEnv) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion")
    }

    sourceSets {
        named("test") {
            kotlin.srcDir(rootProject.file("buildSrc/src/main/kotlin"))
        }
    }
}

kotlin {
    jvmToolchain(21)
}

abstract class Verify16KbPageAlignmentTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val releaseApkDirectory: DirectoryProperty

    @TaskAction
    fun verify() {
        val dir = releaseApkDirectory.get().asFile
        val apkFiles =
            dir
                .walkTopDown()
                .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
                .sortedBy { it.name }
                .toList()

        if (apkFiles.isEmpty()) {
            throw GradleException(
                "No assembled release APK found under ${dir.absolutePath}. Run assembleRelease before verify16KbPageAlignment.",
            )
        }

        apkFiles.forEach { apk ->
            val report = ApkPageAlignmentVerifier.verifyApk(apk)
            if (report.verifiedLibraries.isEmpty()) {
                logger.lifecycle(
                    "16KB Page Alignment Gate PASSED for ${apk.name}: 0 native .so entries (pure DEX/resources).",
                )
            } else {
                val abiSummary =
                    report.verifiedLibraries
                        .groupBy { it.abi }
                        .entries
                        .joinToString(", ") { (abi, libs) -> "$abi=${libs.size}" }
                logger.lifecycle(
                    "16KB Page Alignment Gate PASSED for ${apk.name}: verified ${report.verifiedLibraries.size} " +
                        "uncompressed 16KB-aligned ELF64 .so libraries ($abiSummary).",
                )
            }
        }
    }
}

tasks.register<Verify16KbPageAlignmentTask>("verify16KbPageAlignment") {
    group = "verification"
    description = "Verifies 64-bit ABIs, 16KB uncompressed ZIP alignment, and ELF64 PT_LOAD p_align >= 0x4000 on release APKs."
    dependsOn("assembleRelease")
    releaseApkDirectory.set(layout.buildDirectory.dir("outputs/apk/release"))
}

dependencies {
    implementation(project(":slicer-core"))
    implementation(project(":bambu-3mf"))
    implementation(project(":bambu-lan"))
    implementation(project(":viewport-3d"))
    implementation(project(":cad-script"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.window.size)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.window)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.google.tink.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
