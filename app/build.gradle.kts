import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val releaseSigningPropertiesFile =
    file("C:/Users/AL-Ameen/Documents/PharmacyPOS-Signing/keystore.properties")

val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use { load(it) }
    }
}

val releaseStoreFilePath =
    releaseSigningProperties.getProperty("storeFile")?.trim()?.takeIf { it.isNotEmpty() }

val releaseKeyAlias =
    releaseSigningProperties.getProperty("keyAlias")?.trim()?.takeIf { it.isNotEmpty() }

val releaseStorePassword =
    providers.environmentVariable("PHARMACY_STORE_PASSWORD").orNull

val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    doLast {
        val problems = mutableListOf<String>()

        if (!releaseSigningPropertiesFile.isFile) {
            problems.add("Signing properties file is missing.")
        }

        if (releaseStoreFilePath.isNullOrBlank()) {
            problems.add("storeFile is missing.")
        } else if (!file(releaseStoreFilePath).isFile) {
            problems.add("Keystore file does not exist.")
        }

        if (releaseKeyAlias.isNullOrBlank()) {
            problems.add("keyAlias is missing.")
        }

        if (releaseStorePassword.isNullOrBlank()) {
            problems.add("PHARMACY_STORE_PASSWORD environment variable is missing.")
        }

        if (problems.isNotEmpty()) {
            throw GradleException(
                "Release signing configuration is incomplete:\n" +
                    problems.joinToString("\n") { "- $it" }
            )
        }
    }
}

android {
    namespace = "com.example.myapplication"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.myapplication"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            storeFile = releaseStoreFilePath?.let { file(it) }
                ?: file("missing-release-keystore.p12")
            storePassword = releaseStorePassword.orEmpty()
            keyAlias = releaseKeyAlias.orEmpty()
            keyPassword = releaseStorePassword.orEmpty()
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".test"
        }
        // Daily-use build: same application ID as release, but signed with
        // the local debug key so it can be installed directly from Android Studio.
        // Keep it separate from the .test package used by connectedDebugAndroidTest.
        create("daily") {
            initWith(getByName("debug"))
            applicationIdSuffix = null
            matchingFallbacks += listOf("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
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
    }

    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(platform(libs.kotlinx.serialization.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.animation:animation")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.kotlinx.serialization.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.paging:paging-runtime:3.2.1")
    implementation(libs.androidx.room.paging)

    androidTestImplementation("androidx.room:room-testing:2.8.4")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

tasks.matching {
    name in setOf("assembleRelease", "bundleRelease", "packageRelease")
}.configureEach {
    dependsOn(validateReleaseSigning)
}
