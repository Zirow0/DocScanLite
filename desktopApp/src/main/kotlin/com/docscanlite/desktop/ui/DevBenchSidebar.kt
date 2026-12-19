package com.docscanlite.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.FileUtils
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.navigation.NavigationTracker
import com.docscanlite.ui.screens.camera.DesktopCameraController
import com.docscanlite.ui.screens.camera.DesktopCameraSource
import com.docscanlite.ui.screens.camera.SyntheticDocumentPreset
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import java.awt.Desktop
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

@Composable
fun DevBenchSidebar(
    modifier: Modifier = Modifier,
    cameraController: DesktopCameraController = koinInject(),
    storage: AppStorage = koinInject(),
    documentRepository: DocumentRepository = koinInject(),
    navigationTracker: NavigationTracker = koinInject()
) {
    val currentRoute by navigationTracker.currentRoute.collectAsState()
    val cameraSource by cameraController.source.collectAsState()
    val documents by documentRepository.getAllDocuments().collectAsState(initial = emptyList())
    var recentLogs by remember { mutableStateOf(AppLog.recentLogs()) }

    LaunchedEffect(Unit) {
        while (true) {
            recentLogs = AppLog.recentLogs().takeLast(25)
            delay(500)
        }
    }

    Surface(
        modifier = modifier.fillMaxHeight(),
        tonalElevation = 3.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Linux DevBench",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary
            )

            Text(
                text = "Маршрут: $currentRoute",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )

            HorizontalDivider()

            // Camera source controls
            Text(
                text = "Джерело камери на Linux",
                style = MaterialTheme.typography.titleSmall
            )

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SyntheticDocumentPreset.entries.forEach { preset ->
                    val selected = (cameraSource as? DesktopCameraSource.Preset)?.preset == preset
                    FilterChip(
                        selected = selected,
                        onClick = { cameraController.selectPreset(preset) },
                        label = { Text(preset.title, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        val chooser = JFileChooser().apply {
                            dialogTitle = "Оберіть фото документа (JPEG / PNG)"
                            fileFilter = FileNameExtensionFilter("Images (JPG, PNG)", "jpg", "jpeg", "png")
                        }
                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                            chooser.selectedFile?.let { file ->
                                cameraController.setCustomPhotoFile(file.absolutePath)
                            }
                        }
                    }
                ) {
                    Text("Обрати файл фото...")
                }

                OutlinedButton(
                    onClick = {
                        try {
                            if (Desktop.isDesktopSupported()) {
                                Desktop.getDesktop().open(File(storage.rootDirectoryPath))
                            }
                        } catch (_: Exception) {
                        }
                    }
                ) {
                    Text("Папка даних")
                }
            }

            if (cameraSource is DesktopCameraSource.CustomFile) {
                Text(
                    text = "Файл: ${(cameraSource as DesktopCameraSource.CustomFile).filePath}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            HorizontalDivider()

            // Saved documents in Room SQLite
            Text(
                text = "Room SQLite БД (${documents.size} док.)",
                style = MaterialTheme.typography.titleSmall
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.45f)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (documents.isEmpty()) {
                    item {
                        Text(
                            text = "БД порожня — зробіть знімок і натисніть «Зберегти».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(documents, key = { it.id }) { doc ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp))
                                .padding(8.dp)
                        ) {
                            Text(
                                text = "${doc.name} (${doc.filterName ?: "NONE"})",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${doc.width}×${doc.height} • ${FileUtils.formatFileSize(doc.fileSize)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            // Live diagnostic log feed
            Text(
                text = "Логи діагностики (AppLog)",
                style = MaterialTheme.typography.titleSmall
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.55f)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                items(recentLogs) { entry ->
                    Text(
                        text = entry,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
