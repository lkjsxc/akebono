plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "com.lkjsxc.akebono"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.lkjsxc.akebono"
        minSdk = 30
        // 37 would add a local network prompt that this app does not need.
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
        buildConfigField("String", "SERVER", "\"${providers.gradleProperty("akebono.server").getOrElse("https://akebono.lkjsxc.com")}\"")
        // For a server that asks for one. It lets a device use that server; it opens no device.
        buildConfigField("String", "JOIN", "\"${providers.environmentVariable("AKEBONO_JOIN").getOrElse("")}\"")
        ndk { abiFilters += providers.gradleProperty("akebono.abi").getOrElse("arm64-v8a,x86_64").split(",") }
    }
    // The signing key lives outside the repository. Without it the release build is unsigned.
    providers.environmentVariable("AKEBONO_KEYSTORE").orNull?.let { store ->
        val secret = providers.environmentVariable("AKEBONO_KEYSTORE_PASSWORD").get()
        val own = signingConfigs.create("own") { storeFile = file(store); storePassword = secret; keyAlias = "akebono"; keyPassword = secret }
        buildTypes.getByName("release") { signingConfig = own }
    }
    // Lets a second copy run beside the first while testing: -Pakebono.suffix=.ml
    providers.gradleProperty("akebono.suffix").orNull?.let { suffix -> buildTypes { debug { applicationIdSuffix = suffix } } }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(project(":moonlight"))
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    // Android's own is only a stub outside a device.
    testImplementation("org.json:json:20250517")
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
