import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}
val geminiApiKey: String = localProps.getProperty("GEMINI_API_KEY", "").trim()
val mwdatAppId: String = (
    (project.findProperty("META_WEARABLES_APP_ID") as String?)
        ?: localProps.getProperty("MWDAT_APPLICATION_ID", "0")
    ).trim().ifEmpty { "0" }
val mwdatClientToken: String = (
    (project.findProperty("META_WEARABLES_CLIENT_TOKEN") as String?)
        ?: localProps.getProperty("MWDAT_CLIENT_TOKEN", "0")
    ).trim().ifEmpty { "0" }

android {
    namespace = "com.metaglasses.hub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.metaglasses.hub"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"

        buildConfigField("String", "GEMINI_API_KEY", "\"${geminiApiKey.replace("\"", "\\\"")}\"")

        // Meta Wearables Device Access Toolkit credentials ("0" works in Developer Mode)
        manifestPlaceholders["mwdat_application_id"] = mwdatAppId
        manifestPlaceholders["mwdat_client_token"] = mwdatClientToken

        // Physical Android phone ABIs only (keeps tracked dist APK compact)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        // Workaround for AGP 8.7.3 + Kotlin 2.2.0 AndroidX lint detector binary incompatibility
        disable += setOf(
            "NullSafeMutableLiveData",
            "FrequentlyChangingValue",
            "RememberInComposition",
            "AutoboxingStateCreation"
        )
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.gson)

    // Meta Wearables Device Access Toolkit (DAT 1.1.0)
    implementation(libs.mwdat.core)
    implementation(libs.mwdat.camera)
    implementation(libs.mwdat.mockdevice)

    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

val exportDebugApk by tasks.registering(Copy::class) {
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    into(rootProject.layout.projectDirectory.dir("dist"))
    rename("app-debug.apk", "meta-glasses-hub-debug.apk")
}

afterEvaluate {
    tasks.named("assembleDebug").configure {
        finalizedBy(exportDebugApk)
    }
    tasks.named("build").configure {
        dependsOn("assembleDebug")
    }
}
