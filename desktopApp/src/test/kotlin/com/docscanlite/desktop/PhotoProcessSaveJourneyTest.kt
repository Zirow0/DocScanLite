package com.docscanlite.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.docscanlite.DocScanRootApp
import com.docscanlite.di.desktopPlatformModule
import com.docscanlite.di.sharedAppModule
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.navigation.Destinations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-End Linux Native Skia GUI Journey Test:
 * Gallery -> Camera (Synthetic Document Photo) -> Edit (Bounds Auto-Detection + Filter Processing)
 * -> Save to Room SQLite & Disk -> Document Details (OCR) -> Gallery with Saved Document.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class PhotoProcessSaveJourneyTest {

    private lateinit var tempDataDir: File
    private lateinit var screenshotsDir: File

    @Before
    fun setUp() {
        stopKoinIfNeeded()
        Dispatchers.setMain(Dispatchers.Unconfined)
        tempDataDir = Files.createTempDirectory("docscanlite-linux-e2e-").toFile()
        screenshotsDir = File("build/outputs/linux-gui-journey").apply { mkdirs() }

        startKoin {
            modules(
                desktopPlatformModule(dataDir = tempDataDir, inMemoryDatabase = false),
                sharedAppModule
            )
        }
    }

    @After
    fun tearDown() {
        stopKoinIfNeeded()
        Dispatchers.resetMain()
        tempDataDir.deleteRecursively()
    }

    @Test
    fun fullPhotoProcessAndSaveFlowRendersGuiAndPersistsDocument() = runOnEdt {
        runDesktopComposeUiTest(
            width = 412,
            height = 915
        ) {
            setContent {
                ProvideHeadlessComposeOwners {
                    DocScanRootApp(
                        startDestination = Destinations.Gallery.route,
                        darkTheme = false
                    )
                }
            }

        // Step 1: Verify Empty Gallery & capture screenshot
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText("Немає документів").fetchSemanticsNodes().isNotEmpty()
        }
        saveScreenshot(onRoot().captureToImage(), "01_gallery_empty.png")

        // Step 2: Tap FAB '+' to open CameraScreen & wait for live cyan bounds frame
        onNodeWithTag("fab_add_document").performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag("btn_capture_photo").fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithTag("camera_live_bounds_overlay").fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        saveScreenshot(onRoot().captureToImage(), "02_camera_viewfinder.png")

        // Step 2b: Verify Flash cycle, 3x3 Grid, Zoom 2x -> 1x, and Manual Tap-to-Focus reticle
        onNodeWithTag("btn_camera_flash").performClick() // OFF -> AUTO
        onNodeWithTag("btn_camera_flash").performClick() // AUTO -> ON
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag("camera_flash_badge").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("btn_camera_grid").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag("camera_grid_overlay").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("btn_zoom_2.0").performClick()

        // Pause auto-advance so the 1600ms focus auto-hide delay doesn't immediately clear the reticle
        mainClock.autoAdvance = false
        onNodeWithTag("camera_viewfinder_container").performClick() // triggers manual focus reticle
        mainClock.advanceTimeBy(300L)
        assertTrue(
            onAllNodesWithTag("camera_focus_indicator").fetchSemanticsNodes().isNotEmpty(),
            "Manual focus reticle should be visible right after tapping viewfinder"
        )
        saveScreenshot(onRoot().captureToImage(), "02b_camera_controls_focus_grid_flash_zoom.png")
        mainClock.autoAdvance = true
        waitForIdle()

        // Reset zoom back to 1x and grid/flash off before full-document capture
        onNodeWithTag("btn_zoom_1.0").performClick()
        onNodeWithTag("btn_camera_grid").performClick()
        onNodeWithTag("btn_camera_flash").performClick() // ON -> TORCH
        onNodeWithTag("btn_camera_flash").performClick() // TORCH -> OFF
        waitForIdle()

        // Step 3: Tap Capture button -> takes synthetic document photo & opens EditScreen (BOUNDS tab)
        onNodeWithTag("btn_capture_photo").performClick()
        waitUntil(timeoutMillis = 15_000) {
            onAllNodesWithTag("btn_save_document").fetchSemanticsNodes().any { node ->
                !node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
            }
        }
        waitForIdle()
        saveScreenshot(onRoot().captureToImage(), "03_edit_bounds_detected.png")

        // Step 4: Switch to FILTER tab (auto-applies perspective bounds transform!) and select Ч/Б filter
        onNodeWithTag("tab_FILTER").performClick()
        waitUntil(timeoutMillis = 15_000) {
            onAllNodesWithTag("chip_filter_BLACK_AND_WHITE").fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithTag("btn_save_document").fetchSemanticsNodes().any { node ->
                    !node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
                }
        }
        onNodeWithTag("chip_filter_BLACK_AND_WHITE").performClick()
        // Allow async filter preview bitmap generation to finish
        Thread.sleep(600)
        waitForIdle()
        saveScreenshot(onRoot().captureToImage(), "04_edit_filter_black_and_white.png")

        // Step 5: Tap "Зберегти" -> saves processed JPEG + thumbnail + Room SQLite record & opens DocumentDetails
        onNodeWithTag("btn_save_document").performClick()
        waitUntil(timeoutMillis = 15_000) {
            onAllNodesWithTag("details_document_image").fetchSemanticsNodes().isNotEmpty()
        }
        // Wait for LocalFileImage produceState to decode the saved image on IO
        Thread.sleep(500)
        waitForIdle()
        saveScreenshot(onRoot().captureToImage(), "05_saved_document_details.png")

        // Step 6: Navigate back to Gallery and verify "Документи (1)" with saved card
        onNodeWithTag("btn_details_back").performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText("Документи (1)").fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(400)
        waitForIdle()
        saveScreenshot(onRoot().captureToImage(), "06_gallery_with_saved_document.png")

        // Step 7: Assert Room SQLite DB record & physical files on Linux disk
        val repository = GlobalContext.get().get<DocumentRepository>()
        val savedDocs = runBlocking { repository.getAllDocuments().first() }
        assertEquals(1, savedDocs.size, "Expected exactly 1 saved document in Room SQLite DB")

        val doc = savedDocs.single()
        assertEquals("BLACK_AND_WHITE", doc.filterName)
        assertNotNull(doc.processedPath)
        assertNotNull(doc.bounds)
        assertEquals(8, doc.bounds?.size)

        val originalFile = File(doc.originalPath)
        val processedFile = File(doc.processedPath!!)
        val thumbnailFile = File(doc.thumbnailPath)

        assertTrue(originalFile.exists() && originalFile.length() > 1000, "Original photo file must exist")
        assertTrue(processedFile.exists() && processedFile.length() > 1000, "Processed scan file must exist")
        assertTrue(thumbnailFile.exists() && thumbnailFile.length() > 500, "Thumbnail file must exist")
        assertTrue(doc.width > 200 && doc.height > 200, "Processed image dimensions must be valid")

        // Copy processed output alongside GUI screenshots for visual inspection
        processedFile.copyTo(File(screenshotsDir, "07_saved_processed_scan.jpg"), overwrite = true)
        }
    }

    private fun runOnEdt(block: () -> Unit) {
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            block()
            return
        }
        var failure: Throwable? = null
        javax.swing.SwingUtilities.invokeAndWait {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw it }
    }

    private fun saveScreenshot(image: ImageBitmap, fileName: String) {
        val out = File(screenshotsDir, fileName)
        ImageIO.write(image.toAwtImage(), "png", out)
    }

    private fun stopKoinIfNeeded() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }
}
