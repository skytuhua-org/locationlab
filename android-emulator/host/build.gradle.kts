plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("org.locationlab.androidemulator.host.MainKt")
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":control-protocol"))
    implementation(project(":gpx-core"))
    implementation(project(":simulation-core"))
    implementation(project(":routing"))
    implementation(project(":emulator-bridge"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
}
