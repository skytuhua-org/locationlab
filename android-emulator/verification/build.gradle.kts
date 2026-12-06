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

tasks.register<JavaExec>("exportMotionTraces") {
    group = "verification"
    description = "Export 20s 50 Hz REALISTIC_NOISE CSV traces for all 5 MotionProfiles for external HAR validation."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.locationlab.androidemulator.verification.MotionTraceExportMainKt")
    val outDir = providers.gradleProperty("harTraceOutputDir").orElse("${layout.buildDirectory.get().asFile}/har-traces")
    val seedProp = providers.gradleProperty("harTraceSeed")
    if (seedProp.isPresent) {
        args("--output", outDir.get(), "--seed", seedProp.get())
    } else {
        args("--output", outDir.get())
    }
}
