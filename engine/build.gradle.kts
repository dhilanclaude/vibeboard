import java.time.Duration
// SPDX-License-Identifier: GPL-3.0-only
plugins {
    kotlin("jvm")
}

// Library of the phase-2 word decoder: pure JVM, no Android classes, nothing JVM-only that the app would not have (Java 17 bytecode,
// the keyboard's minSdk 21 APIs only). The evaluation tools live in :engine-eval, which the app does not include.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
}

// a hung test run must fail the build, not stall it
tasks.withType<Test>().configureEach { timeout.set(Duration.ofMinutes(45)) }
