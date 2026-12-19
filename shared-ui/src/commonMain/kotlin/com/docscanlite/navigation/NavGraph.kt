package com.docscanlite.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.docscanlite.ui.screens.boundsedit.BoundsEditScreen
import com.docscanlite.ui.screens.camera.CameraScreen
import com.docscanlite.ui.screens.document.DocumentDetailsScreen
import com.docscanlite.ui.screens.edit.EditScreen
import com.docscanlite.ui.screens.gallery.GalleryScreen
import com.docscanlite.ui.screens.settings.SettingsScreen
import com.docscanlite.ui.screens.splash.SplashScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks active route for Linux DevBench and LLM Agent Debug Bridge
 */
class NavigationTracker {
    private val _currentRoute = MutableStateFlow(Destinations.Splash.route)
    val currentRoute: StateFlow<String> = _currentRoute.asStateFlow()

    fun updateRoute(route: String?) {
        if (route != null) {
            _currentRoute.value = route
        }
    }
}

@Composable
fun NavGraph(
    navController: NavHostController,
    startDestination: String = Destinations.Splash.route,
    navigationTracker: NavigationTracker? = null
) {
    DisposableEffect(navController, navigationTracker) {
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            navigationTracker?.updateRoute(destination.route)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(route = Destinations.Splash.route) {
            SplashScreen(
                onNavigateToGallery = {
                    navController.navigate(Destinations.Gallery.route) {
                        popUpTo(Destinations.Splash.route) { inclusive = true }
                    }
                }
            )
        }

        composable(route = Destinations.Gallery.route) {
            GalleryScreen(
                onNavigateToCamera = {
                    navController.navigate(Destinations.Camera.route)
                },
                onNavigateToDocument = { documentId ->
                    navController.navigate(Destinations.DocumentDetails.createRoute(documentId))
                },
                onNavigateToSettings = {
                    navController.navigate(Destinations.Settings.route)
                }
            )
        }

        composable(route = Destinations.Camera.route) {
            CameraScreen(
                onNavigateBack = {
                    navController.popBackStack()
                },
                onPhotoTaken = { imagePath ->
                    navController.navigate(Destinations.EditDocument.createRouteFromCamera(imagePath))
                }
            )
        }

        composable(
            route = Destinations.BoundsEdit.route,
            arguments = listOf(
                navArgument("imagePath") {
                    type = NavType.StringType
                    nullable = true
                }
            )
        ) { backStackEntry ->
            val rawPath = backStackEntry.arguments?.getString("imagePath") ?: ""
            val imagePath = RouteArgCodec.decode(rawPath)
            BoundsEditScreen(
                imagePath = imagePath,
                onConfirm = { documentId ->
                    navController.navigate(Destinations.DocumentDetails.createRoute(documentId)) {
                        popUpTo(Destinations.Gallery.route)
                    }
                },
                onCancel = {
                    navController.popBackStack()
                }
            )
        }

        composable(
            route = Destinations.DocumentDetails.route,
            arguments = listOf(
                navArgument("documentId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val rawId = backStackEntry.arguments?.getString("documentId") ?: ""
            val documentId = RouteArgCodec.decode(rawId)
            DocumentDetailsScreen(
                documentId = documentId,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onNavigateToEdit = { docId ->
                    navController.navigate(Destinations.EditDocument.createRouteFromDocument(docId))
                }
            )
        }

        composable(
            route = Destinations.EditDocument.route,
            arguments = listOf(
                navArgument("documentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("imagePath") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val documentId = backStackEntry.arguments?.getString("documentId")?.let(RouteArgCodec::decode)
            val imagePath = backStackEntry.arguments?.getString("imagePath")?.let(RouteArgCodec::decode)
            EditScreen(
                documentId = documentId,
                imagePath = imagePath,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onSave = { savedDocumentId ->
                    navController.navigate(Destinations.DocumentDetails.createRoute(savedDocumentId)) {
                        popUpTo(Destinations.Gallery.route)
                    }
                }
            )
        }

        composable(route = Destinations.Settings.route) {
            SettingsScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }
    }
}
