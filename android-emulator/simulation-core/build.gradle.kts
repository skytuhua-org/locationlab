plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":domain"))
    api(project(":gpx-core"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
}
