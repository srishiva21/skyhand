plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlinx.kover")
    id("io.gitlab.arturbosch.detekt")
}

val ciVersionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 10200
val ciVersionName = providers.gradleProperty("versionName").orNull ?: "1.2.0"

android {
    namespace = "io.opensky.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.skyhand.android"
        minSdk = 26
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = ciVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        val ksPath = System.getenv("OPENSKY_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("OPENSKY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("OPENSKY_KEY_ALIAS")
                keyPassword = System.getenv("OPENSKY_KEY_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isPseudoLocalesEnabled = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let {
                signingConfig = it
            }
        }
        // Full R8 + ArtProfile speed, signed with the local debug key for immediate sideload testing.
        create("preview") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    source.setFrom("src/main/java")
}

kover {
    reports {
        filters {
            includes {
                packages(
                    "io.opensky.android.core",
                    "io.opensky.android.commands",
                    "io.opensky.android.controls",
                    "io.opensky.android.providers",
                    "io.opensky.android.rag",
                    "io.opensky.android.design"
                )
            }
            excludes {
                classes(
                    "io.opensky.android.core.AndroidUiController*",
                    "io.opensky.android.core.AndroidScreenSource*",
                    "io.opensky.android.core.AndroidSystemLauncher*",
                    "io.opensky.android.core.AndroidSpeechOutput*"
                )
            }
        }
        verify {
            rule("CoreAndSafetyLineCoverage") {
                minBound(60)
            }
        }
    }
}

tasks.register("verifyFileLineBudget") {
    group = "verification"
    description = "Fails if any production Kotlin source file exceeds 400 lines."
    doLast {
        val offenders = fileTree("src/main/java") { include("**/*.kt") }
            .files
            .map { f -> f to f.readLines().size }
            .filter { (_, lines) -> lines > 400 }
        if (offenders.isNotEmpty()) {
            val detail = offenders.joinToString("\n") { (f, n) -> "  ${f.relativeTo(projectDir)}: $n lines (max 400)" }
            throw GradleException("Production file line budget (<= 400 LOC) exceeded:\n$detail")
        }
    }
}

tasks.register("verifyApkSizeBudget") {
    group = "verification"
    description = "Fails if the R8-minified Release APK exceeds 15 MB (prevents accidental bloat while allowing crisp assets & speed optimizations)."
    dependsOn("assembleRelease")
    doLast {
        val maxBytes = (15 * 1024 * 1024).toLong()
        val releaseDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        val apk = releaseDir.listFiles()?.firstOrNull { it.extension == "apk" }
            ?: throw GradleException("Release APK not found in $releaseDir")
        if (apk.length() > maxBytes) {
            throw GradleException("Release APK size ${apk.length()} bytes exceeds 15 MB guard ($maxBytes bytes).")
        }
        println("APK size guard OK: ${apk.name} = ${apk.length()} bytes (limit $maxBytes bytes)")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
}
