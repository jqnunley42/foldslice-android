plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.foldslice.cadscript"
    compileSdk =
        libs.versions.compileSdk
            .get()
            .toInt()

    defaultConfig {
        minSdk =
            libs.versions.minSdk
                .get()
                .toInt()
    }

    // Library-level androidResources.noCompress is intentionally omitted: AGP does not merge
    // library noCompress rules into :app, and WebViewOpenScadCompiler streams assets via
    // AssetManager.open() (not openFd()), keeping openscad.js deflated (~4.5 MB vs 13.9 MB raw).

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        lintConfig = file("lint.xml")
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion")
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":slicer-core"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.bouncycastle.bcpkix)
}
