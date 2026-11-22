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
