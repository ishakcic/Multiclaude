plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.multiclaude"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.multiclaude"
        minSdk = 24
        targetSdk = 34
        val runNum = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        val patchVer = (runNum - 1).coerceAtLeast(0)
        versionCode = runNum
        versionName = "1.0.$patchVer"
    }

    signingConfigs {
        create("fixed") {
            storeFile = file("release.jks")
            storePassword = "sandbox6x"
            keyAlias = "sandbox"
            keyPassword = "sandbox6x"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.biometric:biometric:1.1.0")
}

tasks.register<Copy>("syncCoreToAssets") {
    from("../core") {
        include("*.js")
    }
    into("src/main/assets/core")
}
tasks.named("preBuild").configure {
    dependsOn("syncCoreToAssets")
}
