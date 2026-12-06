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
