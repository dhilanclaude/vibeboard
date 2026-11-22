plugins {
    kotlin("jvm")
    application
}

// Pure JVM library of the phase-2 word decoder (no Android classes). Runner: see docs/engine-decoder.md.
application {
    mainClass.set("dev.vibeboard.engine.decode.EvalMainKt")
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
}

tasks.test {
    // optional real-data tests: -Dvb.export=<export file> (read from the path, never copied)
    System.getenv("VB_EXPORT")?.let { environment("VB_EXPORT", it) }
}
