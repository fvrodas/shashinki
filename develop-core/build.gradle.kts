plugins {
    alias(libs.plugins.kotlin.jvm)
    // Shares the synthetic NEF builder with the app's tests.
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
    // Public library: every public declaration must be deliberate.
    explicitApi()
}

dependencies {
    // Pure Kotlin: no dependencies beyond the standard library.
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
