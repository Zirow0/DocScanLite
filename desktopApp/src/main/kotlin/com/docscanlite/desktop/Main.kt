package com.docscanlite.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.docscanlite.DocScanRootApp
import com.docscanlite.core.utils.DesktopAppStorage
import com.docscanlite.desktop.agent.HeadlessAgentServer
import com.docscanlite.desktop.ui.DevBenchSidebar
import com.docscanlite.di.desktopPlatformModule
import com.docscanlite.di.sharedAppModule
import com.docscanlite.navigation.Destinations
import com.docscanlite.ui.theme.DocScanLiteTheme
import org.koin.core.context.startKoin
import java.io.File

fun main(args: Array<String>) {
    val headlessAgent = args.contains("--headless-agent")
    val inMemoryDb = args.contains("--in-memory-db")
    val port = args.firstOrNull { it.startsWith("--port=") }
        ?.substringAfter("=")
        ?.toIntOrNull()
        ?: 9742
    val dataDir = args.firstOrNull { it.startsWith("--data-dir=") }
        ?.substringAfter("=")
        ?.let(::File)
        ?: DesktopAppStorage.defaultDesktopDataDir()

    if (headlessAgent) {
        System.setProperty("java.awt.headless", "true")
    }

    startKoin {
        modules(
            desktopPlatformModule(dataDir = dataDir, inMemoryDatabase = inMemoryDb),
            sharedAppModule
        )
    }

    if (headlessAgent) {
        HeadlessAgentServer(port = port).startBlocking()
        return
    }

    application {
        val windowState = rememberWindowState(width = 920.dp, height = 920.dp)
        Window(
            onCloseRequest = ::exitApplication,
            title = "DocScan Lite — Linux Desktop & DevBench",
            state = windowState
        ) {
            DocScanLiteTheme(darkTheme = false) {
                Row(modifier = Modifier.fillMaxSize()) {
                    // Mobile phone viewport (412dp width)
                    Box(
                        modifier = Modifier
                            .width(412.dp)
                            .fillMaxHeight()
                    ) {
                        DocScanRootApp(
                            startDestination = Destinations.Gallery.route,
                            darkTheme = false
                        )
                    }

                    VerticalDivider()

                    // Linux DevBench control & inspection sidebar
                    DevBenchSidebar(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }
    }
}
