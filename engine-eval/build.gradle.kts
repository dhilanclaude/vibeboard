import java.time.Duration
// SPDX-License-Identifier: GPL-3.0-only
plugins {
    kotlin("jvm")
    application
}

// Simulator, evaluation runner, baselines, n-gram model, export reader and the host adapter of the on-device model: tools for the
// dev VM, not part of the keyboard. Runner: see docs/engine-decoder.md.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

application {
    mainClass.set("dev.vibeboard.engine.decode.EvalMainKt")
}

dependencies {
    implementation(project(":engine"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
}

// optional end-to-end test against the real model: -Pvb.llm.lib=<libvb_llm.so built from llm/> -Pvb.llm.model=<gguf>
tasks.test {
    timeout.set(Duration.ofMinutes(45))   // a hung test run must fail the build, not stall it
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 8)
    maxHeapSize = "2g"
    for (p in listOf("vb.llm.lib", "vb.llm.model")) providers.gradleProperty(p).orNull?.let { systemProperty(p, it) }
}
