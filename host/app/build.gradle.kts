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
        // For a server that asks for one. It lets a device use that server; it opens no device.
        buildConfigField("String", "JOIN", "\"${providers.environmentVariable("AKEBONO_JOIN").getOrElse("")}\"")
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

/** Every APK carries the notices: ours, and those of the parts it contains. */
abstract class Notices : DefaultTask() {
    @get:InputFiles abstract val from: ConfigurableFileCollection
    @get:OutputDirectory abstract val into: DirectoryProperty
    @TaskAction fun copy() {
        val folder = into.get().dir("licenses").asFile.apply { mkdirs() }
        from.forEach { it.copyTo(folder.resolve(it.name), overwrite = true) }
    }
}

androidComponents.onVariants { variant ->
    val task = tasks.register<Notices>("notices${variant.name.replaceFirstChar(Char::uppercase)}") {
        from.from(rootDir.resolve("../NOTICE"), rootDir.resolve("../LICENSE"), fileTree(rootDir.resolve("licenses")))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(task, Notices::into)
}
