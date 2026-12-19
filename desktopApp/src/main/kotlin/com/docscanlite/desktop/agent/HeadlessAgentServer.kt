package com.docscanlite.desktop.agent

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.docscanlite.DocScanRootApp
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.navigation.Destinations
import com.docscanlite.navigation.NavigationTracker
import com.docscanlite.ui.screens.camera.DesktopCameraController
import com.docscanlite.ui.screens.camera.SyntheticDocumentPreset
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import javax.swing.SwingUtilities

/**
 * Headless Skia renderer + HTTP JSON/PNG Debug Bridge on 127.0.0.1:<port>
 * Allows an LLM agent to inspect live UI screenshots, query Room DB & AppLog state,
 * inject camera scenes, and send pointer clicks/drags on Linux without X11 or KVM.
 */
@OptIn(ExperimentalComposeUiApi::class)
class HeadlessAgentServer(
    private val port: Int = 9742,
    private val width: Int = 412,
    private val height: Int = 915
) : KoinComponent {

    private val storage: AppStorage by inject()
    private val repository: DocumentRepository by inject()
    private val tracker: NavigationTracker by inject()
    private val cameraController: DesktopCameraController by inject()

    private lateinit var scene: ImageComposeScene
    private var virtualTimeNanos: Long = 1_000_000L

    fun startBlocking() {
        onEdtSync {
            scene = ImageComposeScene(
                width = width,
                height = height,
                density = Density(1f)
            ) {
                com.docscanlite.desktop.ProvideHeadlessComposeOwners {
                    DocScanRootApp(startDestination = Destinations.Gallery.route, darkTheme = false)
                }
            }
            pumpFrames(5)
        }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)

        server.createContext("/health") { ex ->
            respondJson(ex, 200, """{"status":"ok","mode":"headless-agent","width":$width,"height":$height}""")
        }

        server.createContext("/ui/screenshot") { ex ->
            try {
                val query = parseQuery(ex.requestURI.rawQuery)
                val pngBytes = onEdtResult {
                    pumpFrames(3)
                    val img = scene.render(virtualTimeNanos)
                    img.encodeToData(EncodedImageFormat.PNG)?.bytes
                        ?: ByteArray(0)
                }
                query["out"]?.let { outPath ->
                    val outFile = File(outPath)
                    outFile.parentFile?.mkdirs()
                    outFile.writeBytes(pngBytes)
                }
                ex.responseHeaders.set("Content-Type", "image/png")
                ex.sendResponseHeaders(200, pngBytes.size.toLong())
                ex.responseBody.use { it.write(pngBytes) }
            } catch (e: Exception) {
                respondJson(ex, 500, """{"error":"${escapeJson(e.message ?: "render failed")}"}""")
            }
        }

        server.createContext("/ui/click") { ex ->
            val q = parseQuery(ex.requestURI.rawQuery)
            val x = q["x"]?.toFloatOrNull()
            val y = q["y"]?.toFloatOrNull()
            if (x == null || y == null) {
                respondJson(ex, 400, """{"error":"Missing x or y query parameter"}""")
                return@createContext
            }
            onEdtSync {
                val pos = Offset(x, y)
                scene.sendPointerEvent(PointerEventType.Press, pos)
                pumpFrames(2)
                scene.sendPointerEvent(PointerEventType.Release, pos)
                pumpFrames(5)
            }
            respondJson(ex, 200, """{"clicked":true,"x":$x,"y":$y,"route":"${escapeJson(tracker.currentRoute.value)}"}""")
        }

        server.createContext("/camera/preset") { ex ->
            val q = parseQuery(ex.requestURI.rawQuery)
            val name = q["name"] ?: ""
            val preset = SyntheticDocumentPreset.entries.find { it.name.equals(name, ignoreCase = true) }
            if (preset == null) {
                respondJson(ex, 400, """{"error":"Unknown preset: ${escapeJson(name)}"}""")
                return@createContext
            }
            cameraController.selectPreset(preset)
            onEdtSync { pumpFrames(2) }
            respondJson(ex, 200, """{"preset":"${preset.name}"}""")
        }

        server.createContext("/camera/file") { ex ->
            val q = parseQuery(ex.requestURI.rawQuery)
            val path = q["path"] ?: ""
            val ok = cameraController.setCustomPhotoFile(path)
            onEdtSync { pumpFrames(2) }
            respondJson(ex, if (ok) 200 else 404, """{"loaded":$ok,"path":"${escapeJson(path)}"}""")
        }

        server.createContext("/debug/state") { ex ->
            val docs = runBlocking { repository.getAllDocuments().first() }
            val docsJson = docs.joinToString(",") { d ->
                """{"id":"${escapeJson(d.id)}","name":"${escapeJson(d.name)}","filter":"${escapeJson(d.filterName ?: "NONE")}","width":${d.width},"height":${d.height},"fileSize":${d.fileSize},"processedPath":"${escapeJson(d.processedPath ?: "")}","ocrText":${if (d.ocrText == null) "null" else "\"${escapeJson(d.ocrText!!)}\""}}"""
            }
            val logsJson = AppLog.recentLogs().takeLast(30).joinToString(",") { "\"${escapeJson(it)}\"" }
            val json = """{"route":"${escapeJson(tracker.currentRoute.value)}","storageRoot":"${escapeJson(storage.rootDirectoryPath)}","documentCount":${docs.size},"documents":[$docsJson],"recentLogs":[$logsJson]}"""
            respondJson(ex, 200, json)
        }

        server.start()
        AppLog.d("HeadlessAgentServer", "Listening on http://127.0.0.1:$port")
        println("DOCSCAN_AGENT_READY http://127.0.0.1:$port")

        Thread.currentThread().join()
    }

    private fun pumpFrames(count: Int) {
        repeat(count) {
            virtualTimeNanos += 16_000_000L
            scene.render(virtualTimeNanos)
        }
    }

    private fun onEdtSync(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) {
            block()
        } else {
            SwingUtilities.invokeAndWait(block)
        }
    }

    private fun <T> onEdtResult(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var res: T? = null
        var err: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                res = block()
            } catch (t: Throwable) {
                err = t
            }
        }
        err?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return res as T
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else {
                val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
                val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
                k to v
            }
        }.toMap()
    }

    private fun respondJson(ex: HttpExchange, code: Int, json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}
