package com.docscanlite.di

import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.DesktopAppStorage
import com.docscanlite.data.platform.createDesktopDatabase
import com.docscanlite.data.platform.createDesktopPreferencesManager
import com.docscanlite.export.image.DesktopDocumentExporter
import com.docscanlite.export.image.DocumentExporter
import com.docscanlite.ocr.DesktopOcrService
import com.docscanlite.ocr.PlatformOcrService
import com.docscanlite.ui.screens.camera.CameraCaptureController
import com.docscanlite.ui.screens.camera.DesktopCameraController
import org.koin.dsl.bind
import org.koin.dsl.module
import java.io.File

fun desktopPlatformModule(
    dataDir: File = DesktopAppStorage.defaultDesktopDataDir(),
    inMemoryDatabase: Boolean = false
) = module {
    single<AppStorage> { DesktopAppStorage(dataDir) }
    single { createDesktopDatabase(dataDir, inMemory = inMemoryDatabase) }
    single { createDesktopPreferencesManager(dataDir) }
    single<PlatformOcrService> { DesktopOcrService() }
    single<DocumentExporter> { DesktopDocumentExporter(get()) }
    single { DesktopCameraController(get(), get()) } bind CameraCaptureController::class
}
