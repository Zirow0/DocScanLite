package com.docscanlite.di

import com.docscanlite.data.local.database.AppDatabase
import com.docscanlite.data.repository.DocumentRepositoryImpl
import com.docscanlite.data.repository.OcrRepositoryImpl
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.domain.repository.OcrRepository
import com.docscanlite.domain.usecase.DeleteDocumentUseCase
import com.docscanlite.domain.usecase.GetAllDocumentsUseCase
import com.docscanlite.domain.usecase.GetDocumentsUseCase
import com.docscanlite.domain.usecase.ProcessImageUseCase
import com.docscanlite.domain.usecase.SaveDocumentUseCase
import com.docscanlite.domain.usecase.SearchDocumentsUseCase
import com.docscanlite.imageprocessing.detector.DocumentBoundsDetector
import com.docscanlite.imageprocessing.transform.PerspectiveTransform
import com.docscanlite.navigation.NavigationTracker
import com.docscanlite.ui.screens.boundsedit.BoundsEditViewModel
import com.docscanlite.ui.screens.camera.CameraViewModel
import com.docscanlite.ui.screens.document.DocumentDetailsViewModel
import com.docscanlite.ui.screens.edit.EditViewModel
import com.docscanlite.ui.screens.gallery.GalleryViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val sharedAppModule = module {
    // Database DAO & Repositories
    single { get<AppDatabase>().documentDao() }
    single<DocumentRepository> { DocumentRepositoryImpl(get()) }
    single<OcrRepository> { OcrRepositoryImpl(get()) }

    // Image Processing
    single { DocumentBoundsDetector() }
    single { PerspectiveTransform() }

    // Domain UseCases
    factory { GetAllDocumentsUseCase(get()) }
    factory { GetDocumentsUseCase(get()) }
    factory { SearchDocumentsUseCase(get()) }
    factory { SaveDocumentUseCase(get()) }
    factory { DeleteDocumentUseCase(get()) }
    factory { ProcessImageUseCase(get()) }

    // Navigation state observability (DevBench & LLM Agent Bridge)
    single { NavigationTracker() }

    // Multiplatform ViewModels
    viewModel { GalleryViewModel(get(), get(), get()) }
    viewModel { CameraViewModel(get()) }
    viewModel { EditViewModel(get(), get(), get(), get(), get()) }
    viewModel { DocumentDetailsViewModel(get(), get(), get(), get()) }
    viewModel { BoundsEditViewModel(get(), get(), get(), get()) }
}
