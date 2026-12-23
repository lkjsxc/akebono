plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "com.lkjsxc.akebono"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.lkjsxc.akebono"
        minSdk = 30
        // 37 would add a local network prompt that this app does not need.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "SERVER", "\"${providers.gradleProperty("akebono.server").getOrElse("https://akebono.lkjsxc.com")}\"")
        ndk { abiFilters += providers.gradleProperty("akebono.abi").getOrElse("arm64-v8a,x86_64").split(",") }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
