import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.playPublisher)
}

kotlin {
    androidTarget {
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
        instrumentedTestVariant.sourceSetTree.set(org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetTree.test)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
            export(projects.core)
        }
    }
    
    sourceSets {
        androidMain.dependencies {
            implementation(compose.preview)
            implementation(libs.androidx.activity.compose)
        }
        commonMain.dependencies {
            api(projects.core)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(compose.components.uiToolingPreview)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
        }
        // Robolectric hosts the shared Compose UI tests in the JVM unit test run.
        androidUnitTest.dependencies {
            implementation(libs.robolectric)
        }
        val androidInstrumentedTest by getting {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.core)
                implementation(libs.androidx.testExt.junit)
                implementation(libs.compose.ui.test.junit4)
            }
        }
    }
}

// The release key lives outside the repository (docs/RELEASING.md). Without the file, release builds stay unsigned.
val releaseSigning = Properties().apply {
    val file = file(
        providers.gradleProperty("offwire.signingProperties").orNull
            ?: "${System.getProperty("user.home")}/.offwire-signing/signing.properties"
    )
    if (file.isFile) file.inputStream().use(::load)
}

// Google Play uploads with Gradle Play Publisher (docs/RELEASING.md, "Publishing to Google Play"). The service
// account key lives beside the release key, outside the repository; without it only the publish tasks fail.
play {
    serviceAccountCredentials.set(
        file(
            providers.gradleProperty("offwire.playCredentials").orNull
                ?: "${System.getProperty("user.home")}/.offwire-signing/play-service-account.json"
        )
    )
    track.set("internal")
    defaultToAppBundles.set(true)
    releaseStatus.set(com.github.triplet.gradle.androidpublisher.ReleaseStatus.COMPLETED)
}

// True when this run builds an app bundle (bundleRelease, bundleDebug, or a Play upload such as
// publishReleaseBundle, which builds one), the form Google Play takes.
val playBundle = gradle.startParameter.taskNames.any {
    val task = it.substringAfterLast(':')
    task.startsWith("bundle") || (task.startsWith("publish") && (task.endsWith("Bundle") || task.endsWith("Apps")))
}
// aapt's own default, which setting ignoreAssetsPattern would otherwise replace.
val DEFAULT_IGNORE_ASSETS = "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~"

android {
    namespace = "com.chrishonson.gemmavoice.classic"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "app.offwire.classic"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 602
        versionName = "0.6.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    androidResources {
        // Keep the ~131 MB Parakeet encoder (and other ONNX models) stored so they load without inflating.
        noCompress += "onnx"
        // An app bundle carries these two folders in :model-pack, so they stay out of its base module.
        if (playBundle) ignoreAssetsPattern = "$DEFAULT_IGNORE_ASSETS:<dir>parakeet:<dir>router"
    }
    assetPacks += ":model-pack"
    packaging {
        jniLibs {
            // Only the x86 emulator build of the sherpa-onnx AAR ships libonnxruntime.so; arm64 has none.
            pickFirsts += "lib/x86/libonnxruntime.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    signingConfigs {
        if (!releaseSigning.isEmpty) {
            create("release") {
                storeFile = file(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            manifestPlaceholders["sttBenchEnabled"] = "true"
            manifestPlaceholders["llmBenchEnabled"] = "true"
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            // Phones are arm64. The other ABIs only serve emulators and would double the download.
            ndk { abiFilters += "arm64-v8a" }
            manifestPlaceholders["sttBenchEnabled"] = "false"
            manifestPlaceholders["llmBenchEnabled"] = "false"
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

compose.resources {
    packageOfResClass = "com.chrishonson.gemmavoice.classic.resources"
}

kover {
    reports {
        filters {
            excludes {
                annotatedBy("androidx.compose.runtime.Composable")
                classes(
                    "*.generated.resources.*",
                    "*ComposableSingletons*",
                    "*MainActivity*",
                    "*SttBenchmarkActivity*",
                    "*LlmBenchmarkActivity*"
                )
            }
        }
        verify {
            rule {
                // Screens are Composables and excluded; theme and benchmark tooling are what remains.
                minBound(30)
            }
        }
    }
}

dependencies {
    debugImplementation(compose.uiTooling)
    debugImplementation(libs.compose.ui.test.manifest)
}

detekt {
    toolVersion = libs.versions.detekt.get()
    config.setFrom(file("../config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    allRules = false
    autoCorrect = false
    source.setFrom(files("src"))
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    reports {
        html.required.set(true)
        xml.required.set(true)
        txt.required.set(false)
        sarif.required.set(false)
    }
}

