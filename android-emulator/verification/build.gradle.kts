plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":control-protocol"))
    implementation(project(":gpx-core"))
    implementation(project(":simulation-core"))
    implementation(project(":routing"))
    implementation(project(":emulator-bridge"))
    implementation(project(":host"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotest.property)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.register<JavaExec>("runLiveQualification") {
    group = "verification"
    description = "Run live M0/M7 qualification probes against a booted official Android Emulator."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.locationlab.androidemulator.verification.LiveEmulatorQualificationMainKt")
    val outDir = providers.gradleProperty("qualificationOutputDir").orElse("${rootProject.layout.buildDirectory.get().asFile}/evidence")
    args("--output", outDir.get())
}
