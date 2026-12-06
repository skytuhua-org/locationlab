plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":domain"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
}
