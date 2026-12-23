plugins { kotlin("jvm") version "2.2.10" }

// Generated picture and tone, for proving the protocol without a phone.
val demo: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations["demoImplementation"].extendsFrom(configurations.implementation.get())

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation("io.github.jaredmdobson:concentus:1.0.2")
    testImplementation(kotlin("test"))
}
tasks.test { useJUnitPlatform() }

/** Everything needed to start the test host with plain java. */
tasks.register<Sync>("demoFiles") {
    from(demo.runtimeClasspath)
    into(providers.gradleProperty("demoDir").map { file(it) }.orElse(layout.buildDirectory.dir("demo").map { it.asFile }))
}
