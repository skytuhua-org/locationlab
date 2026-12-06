plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":gpx-core"))
    implementation(project(":simulation-core"))
    implementation(project(":routing"))
    implementation(project(":emulator-bridge"))
    implementation(project(":host"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotest.property)
}
