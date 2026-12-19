package com.docscanlite.di

import android.content.Context
import com.docscanlite.core.utils.AndroidAppStorage
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.data.platform.createAndroidDatabase
import com.docscanlite.data.platform.createAndroidPreferencesManager
import com.docscanlite.export.image.AndroidDocumentExporter
import com.docscanlite.export.image.DocumentExporter
import com.docscanlite.ocr.AndroidOcrService
import com.docscanlite.ocr.PlatformOcrService
import com.docscanlite.ui.screens.camera.AndroidCameraXController
import com.docscanlite.ui.screens.camera.CameraCaptureController
import org.koin.dsl.module

fun androidPlatformModule(appContext: Context) = module {
    single<AppStorage> { AndroidAppStorage(appContext) }
    single { createAndroidDatabase(appContext) }
    single { createAndroidPreferencesManager(appContext) }
    single<PlatformOcrService> { AndroidOcrService(appContext) }
    single<DocumentExporter> { AndroidDocumentExporter(appContext) }
    single<CameraCaptureController> { AndroidCameraXController(get(), get()) }
}
