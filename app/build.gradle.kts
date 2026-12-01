import java.util.zip.ZipFile

plugins {
    id("com.android.application")
}

val ortVersion = "1.19.2"
val ortExtractDir = layout.buildDirectory.dir("ort_extracted").get().asFile
val ortHeadersDir = File(ortExtractDir, "headers")
val ortLibsDir = File(ortExtractDir, "jni/arm64-v8a")

val ortAarConfig by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val extractOrtSdk by tasks.registering {
    outputs.dir(ortExtractDir)
    doLast {
        ortHeadersDir.mkdirs()
        ortLibsDir.mkdirs()
        val aarFile = ortAarConfig.resolve().firstOrNull { it.name.endsWith(".aar") }
            ?: error("onnxruntime-android AAR not found in configuration")
        ZipFile(aarFile).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                if (!entry.isDirectory) {
                    if (entry.name.endsWith(".h") && entry.name.contains("onnxruntime")) {
                        val outFile = File(ortHeadersDir, File(entry.name).name)
                        zip.getInputStream(entry).use { inp -> outFile.outputStream().use { inp.copyTo(it) } }
                    } else if (entry.name == "jni/arm64-v8a/libonnxruntime.so") {
                        val outFile = File(ortLibsDir, "libonnxruntime.so")
                        zip.getInputStream(entry).use { inp -> outFile.outputStream().use { inp.copyTo(it) } }
                    }
                }
            }
        }
        check(File(ortHeadersDir, "onnxruntime_c_api.h").exists()) {
            "onnxruntime_c_api.h missing after extracting ${aarFile.name}"
        }
    }
}

android {
    namespace = "com.belial.voicechanger"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.belial.voicechanger"
        minSdk = 28
        targetSdk = 35
        versionCode = 600
        versionName = "6.0.0-StudioPro"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-O3")
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DBELIAL_ORT_INCLUDE_DIR=${ortHeadersDir.absolutePath}"
                )
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sign with debug key by default if no release keystore env is provided,
            // so CI builds produce directly installable v2/v3 signed APKs.
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            pickFirsts += listOf("lib/arm64-v8a/libonnxruntime.so")
        }
        resources {
            excludes += listOf("META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/java")
            // Exclude compile-only Xposed stubs from APK DEX while keeping them available during compilation
        }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) {
        dependsOn(extractOrtSdk)
    }
}

dependencies {
    ortAarConfig("com.microsoft.onnxruntime:onnxruntime-android:$ortVersion")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:$ortVersion")
    compileOnly(project(":xposed-stubs"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
