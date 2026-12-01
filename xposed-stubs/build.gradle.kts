plugins {
    id("java-library")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    val androidHome = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: ""
    val androidJar = file("$androidHome/platforms/android-35/android.jar")
    if (androidJar.exists()) {
        compileOnly(files(androidJar))
    }
}
