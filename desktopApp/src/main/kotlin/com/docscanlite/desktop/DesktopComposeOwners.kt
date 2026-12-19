package com.docscanlite.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/**
 * Provides LifecycleOwner & ViewModelStoreOwner for headless Compose Desktop hosts
 * (ImageComposeScene and runDesktopComposeUiTest), where Window does not automatically
 * install LocalLifecycleOwner.
 */
@Composable
fun ProvideHeadlessComposeOwners(
    content: @Composable () -> Unit
) {
    val lifecycleOwner = remember {
        object : LifecycleOwner {
            private val registry = LifecycleRegistry.createUnsafe(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry

            fun destroy() {
                registry.currentState = Lifecycle.State.DESTROYED
            }
        }
    }

    val viewModelStoreOwner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = ViewModelStore()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            lifecycleOwner.destroy()
            viewModelStoreOwner.viewModelStore.clear()
        }
    }

    CompositionLocalProvider(
        LocalLifecycleOwner provides lifecycleOwner,
        LocalViewModelStoreOwner provides viewModelStoreOwner,
        content = content
    )
}
