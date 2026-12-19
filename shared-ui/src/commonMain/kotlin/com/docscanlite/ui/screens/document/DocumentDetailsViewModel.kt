package com.docscanlite.ui.screens.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.PlatformTime
import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.Document
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.domain.usecase.ProcessImageUseCase
import com.docscanlite.export.image.DocumentExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DocumentDetailsViewModel(
    private val storage: AppStorage,
    private val documentRepository: DocumentRepository,
    private val processImageUseCase: ProcessImageUseCase,
    private val documentExporter: DocumentExporter
) : ViewModel() {

    private val _uiState = MutableStateFlow<DocumentDetailsUiState>(DocumentDetailsUiState.Loading)
    val uiState: StateFlow<DocumentDetailsUiState> = _uiState.asStateFlow()

    fun loadDocument(documentId: String) {
        viewModelScope.launch {
            _uiState.value = DocumentDetailsUiState.Loading
            when (val result = documentRepository.getDocumentById(documentId)) {
                is Result.Success -> _uiState.value = DocumentDetailsUiState.Success(result.data)
                is Result.Error -> _uiState.value = DocumentDetailsUiState.Error(
                    result.exception.message ?: "Failed to load document"
                )
                is Result.Loading -> {}
            }
        }
    }

    fun deleteDocument(documentId: String) {
        viewModelScope.launch {
            documentRepository.deleteDocument(documentId)
        }
    }

    fun shareDocument(): String? {
        val currentState = _uiState.value
        if (currentState !is DocumentDetailsUiState.Success) return null

        val document = currentState.document
        val imagePath = document.processedPath ?: document.originalPath
        if (!storage.fileExists(imagePath)) return null

        return documentExporter.shareOrExportImage(imagePath)
    }

    fun processDocumentWithOcr(document: Document) {
        viewModelScope.launch {
            _uiState.value = DocumentDetailsUiState.Loading
            try {
                withContext(Dispatchers.IO) {
                    val targetPath = document.processedPath?.takeIf { storage.fileExists(it) }
                        ?: document.originalPath

                    when (val ocrResult = processImageUseCase(targetPath)) {
                        is Result.Success -> {
                            val updatedDocument = document.copy(
                                ocrText = ocrResult.data.text,
                                modifiedAt = PlatformTime.nowMillis()
                            )
                            when (documentRepository.updateDocument(updatedDocument)) {
                                is Result.Success -> {
                                    AppLog.d("DocumentDetailsVM", "OCR completed for ${document.id}")
                                    withContext(Dispatchers.Main) {
                                        _uiState.value = DocumentDetailsUiState.Success(updatedDocument)
                                    }
                                }
                                is Result.Error -> {
                                    withContext(Dispatchers.Main) {
                                        _uiState.value = DocumentDetailsUiState.Error("Failed to save OCR result")
                                    }
                                }
                                is Result.Loading -> {}
                            }
                        }
                        is Result.Error -> {
                            withContext(Dispatchers.Main) {
                                _uiState.value = DocumentDetailsUiState.Error(
                                    ocrResult.exception.message ?: "OCR processing failed"
                                )
                            }
                        }
                        is Result.Loading -> {}
                    }
                }
            } catch (e: Exception) {
                _uiState.value = DocumentDetailsUiState.Error(e.message ?: "Unknown error occurred")
            }
        }
    }
}

sealed class DocumentDetailsUiState {
    data object Loading : DocumentDetailsUiState()
    data class Success(val document: Document) : DocumentDetailsUiState()
    data class Error(val message: String) : DocumentDetailsUiState()
}
