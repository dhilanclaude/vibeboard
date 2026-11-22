// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Vibeboard has no network permission and its own code does not touch the network: the model is downloaded in the
 * browser and imported from a file. This test makes the suite fail if that changes by accident: any network API in our
 * packages (dev.vibeboard.*, the :llm module including its native code) or an INTERNET permission in a manifest.
 */
class OfflineTest {
    // unit tests run in the module directory (app/)
    private val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
    private val root = appDir.parentFile

    private val banned = listOf(
        "java.net.URL", "java.net.Socket", "java.net.ServerSocket", "java.net.DatagramSocket", "java.net.HttpURLConnection",
        "java.net.URLConnection", "HttpURLConnection", "HttpsURLConnection", "URLConnection", "javax.net.", "okhttp", "OkHttp",
        "HttpClient", "android.net.http", "DownloadManager", "WebView", "java.net.http", "retrofit", "ktor", "InetAddress",
        "openConnection", "openStream()",
    )
    private val bannedNative = listOf("sys/socket.h", "netinet/", "arpa/inet.h", "netdb.h", "curl/curl.h", "socket(", "getaddrinfo", "httplib")

    private fun sources(dir: File, exts: Set<String>) =
        dir.walkTopDown().filter { it.isFile && it.extension in exts }.toList()

    private fun scan(files: List<File>, words: List<String>) = files.flatMap { f ->
        f.readLines().withIndex().filter { (_, l) -> !l.trim().startsWith("//") && !l.trim().startsWith("*") && words.any { l.contains(it) } }
            .map { (i, l) -> "${f.relativeTo(root)}:${i + 1}: ${l.trim().take(100)}" }
    }

    @Test fun ourOwnCodeUsesNoNetworkApis() {
        val own = sources(File(appDir, "src/main/java/dev/vibeboard"), setOf("kt", "java")) +
            sources(File(root, "llm/src/main/java"), setOf("kt", "java"))
        assertTrue(own.size > 20, "found ${own.size} source files: wrong working directory?")
        val hits = scan(own, banned)
        assertTrue(hits.isEmpty(), "network API in our code:\n" + hits.joinToString("\n"))
    }

    @Test fun ourNativeCodeUsesNoNetworkApis() {
        val native = sources(File(root, "llm/src/main/cpp"), setOf("cpp", "h", "c"))
        assertTrue(native.size >= 3)
        val hits = scan(native, bannedNative)
        assertTrue(hits.isEmpty(), "network API in our native code:\n" + hits.joinToString("\n"))
    }

    @Test fun noManifestDeclaresInternet() {
        val manifests = mutableListOf(File(appDir, "src/main/AndroidManifest.xml"), File(root, "llm/src/main/AndroidManifest.xml"))
        // the merged manifests (all libraries included) when the build left them
        File(appDir, "build/intermediates").takeIf { it.isDirectory }?.walkTopDown()
            ?.filter { it.isFile && it.name == "AndroidManifest.xml" && it.path.contains("merged_manifest") }?.let { manifests += it }
        assertTrue(manifests.all { it.isFile })
        val bad = manifests.filter { it.readText().contains("android.permission.INTERNET") }
        assertTrue(bad.isEmpty(), "INTERNET permission in: " + bad.joinToString { it.relativeTo(root).path })
    }
}
