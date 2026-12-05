// SPDX-License-Identifier: GPL-3.0-only
plugins {
    id("com.android.library")
}

android {
    namespace = "dev.vibeboard.llm"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 21
        ndk {
            abiFilters.clear()
            abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        }
        externalNativeBuild {
            cmake {
                // llama.cpp needs posix_madvise (API 23); NativeLlm only loads the library on API 23+
                arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_ARM_NEON=ON", "-DANDROID_PLATFORM=android-23")
            }
        }
        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // the app's build types: the library must offer the same names so that every app variant resolves it
    buildTypes {
        create("nouserlib")
        create("research")
        create("runTests")
        create("debugNoMinify")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // optional end-to-end JNI test on the host: -Pvb.llm.libdir=<dir with libvb_llm.so> -Pvb.llm.model=<gguf file>  (ModelSwapHostTest also -Pvb.llm.model2=<another gguf file>)
        unitTests.all { test ->
            val libdir = providers.gradleProperty("vb.llm.libdir").orNull
            if (libdir != null) test.jvmArgs("-Djava.library.path=$libdir")
            providers.gradleProperty("vb.llm.model").orNull?.let { test.systemProperty("vb.llm.model", it) }
            providers.gradleProperty("vb.llm.model2").orNull?.let { test.systemProperty("vb.llm.model2", it) }
        }
    }
}

dependencies {
    testImplementation(project(":engine"))
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit")
}
