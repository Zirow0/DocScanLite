package com.docscanlite

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import com.docscanlite.navigation.Destinations
import com.docscanlite.navigation.NavGraph
import com.docscanlite.navigation.NavigationTracker
import com.docscanlite.ui.theme.DocScanLiteTheme
import org.koin.compose.koinInject

/**
 * Shared root Compose tree used identically on Android and Linux Desktop
 */
@Composable
fun DocScanRootApp(
    startDestination: String = Destinations.Splash.route,
    darkTheme: Boolean? = null
) {
    val tracker: NavigationTracker = koinInject()
    val content: @Composable () -> Unit = {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            val navController = rememberNavController()
            NavGraph(
                navController = navController,
                startDestination = startDestination,
                navigationTracker = tracker
            )
        }
    }

    if (darkTheme != null) {
        DocScanLiteTheme(darkTheme = darkTheme, content = content)
    } else {
        DocScanLiteTheme(content = content)
    }
}
