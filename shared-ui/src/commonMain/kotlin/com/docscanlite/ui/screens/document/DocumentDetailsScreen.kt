package com.docscanlite.ui.screens.document

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docscanlite.core.utils.FileUtils
import com.docscanlite.core.utils.PlatformTime
import com.docscanlite.domain.model.Document
import com.docscanlite.ui.common.LocalFileImage
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailsScreen(
    documentId: String,
    onNavigateBack: () -> Unit,
    onNavigateToEdit: (String) -> Unit = {},
    viewModel: DocumentDetailsViewModel = koinViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    var showDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(documentId) {
        viewModel.loadDocument(documentId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    when (val state = uiState) {
                        is DocumentDetailsUiState.Success -> {
                            Text(
                                text = state.document.name,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        else -> {
                            Text(text = "Документ", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("btn_details_back")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад"
                        )
                    }
                },
                actions = {
                    if (uiState is DocumentDetailsUiState.Success) {
                        val document = (uiState as DocumentDetailsUiState.Success).document
                        if (document.ocrText == null) {
                            IconButton(
                                onClick = { viewModel.processDocumentWithOcr(document) },
                                modifier = Modifier.testTag("btn_ocr")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TextFields,
                                    contentDescription = "Розпізнати текст"
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { viewModel.shareDocument() },
                        modifier = Modifier.testTag("btn_share")
                    ) {
                        Icon(imageVector = Icons.Default.Share, contentDescription = "Поділитися")
                    }
                    IconButton(
                        onClick = { onNavigateToEdit(documentId) },
                        modifier = Modifier.testTag("btn_edit")
                    ) {
                        Icon(imageVector = Icons.Default.Edit, contentDescription = "Редагувати")
                    }
                    IconButton(
                        onClick = { showDeleteDialog = true },
                        modifier = Modifier.testTag("btn_delete")
                    ) {
                        Icon(imageVector = Icons.Default.Delete, contentDescription = "Видалити")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { paddingValues ->
        when (val state = uiState) {
            is DocumentDetailsUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(paddingValues),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            is DocumentDetailsUiState.Success -> {
                DocumentContent(
                    document = state.document,
                    modifier = Modifier.fillMaxSize().padding(paddingValues)
                )
            }
            is DocumentDetailsUiState.Error -> {
                ErrorState(
                    message = state.message,
                    onRetry = { viewModel.loadDocument(documentId) },
                    modifier = Modifier.fillMaxSize().padding(paddingValues)
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text(text = "Видалити документ?") },
            text = { Text(text = "Документ буде видалено назавжди. Цю дію не можна скасувати.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteDocument(documentId)
                        showDeleteDialog = false
                        onNavigateBack()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("Видалити")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Скасувати")
                }
            }
        )
    }
}

@Composable
private fun DocumentContent(
    document: Document,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        LocalFileImage(
            path = document.processedPath ?: document.originalPath,
            contentDescription = document.name,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("details_document_image"),
            contentScale = ContentScale.Fit,
            maxSize = 2048
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            tonalElevation = 2.dp
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(text = document.name, style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "Створено: ${PlatformTime.formatDateTime(document.createdAt)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Розмір: ${document.width} × ${document.height}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Файл: ${FileUtils.formatFileSize(document.fileSize)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                document.ocrText?.let { text ->
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Text(
                        text = "Розпізнаний текст:",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("details_ocr_text")
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = "Помилка",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.error
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onRetry) {
                Text("Спробувати знову")
            }
        }
    }
}
