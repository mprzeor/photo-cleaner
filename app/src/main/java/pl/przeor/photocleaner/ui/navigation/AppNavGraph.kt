package pl.przeor.photocleaner.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import pl.przeor.photocleaner.di.AppContainer
import pl.przeor.photocleaner.geo.ui.GeoFinderApp
import pl.przeor.photocleaner.thumbnails.ThumbnailsScreen
import pl.przeor.photocleaner.timeline.ui.TimelineApp
import pl.przeor.photocleaner.ui.home.HomeScreen
import pl.przeor.photocleaner.ui.home.HomeViewModel
import pl.przeor.photocleaner.ui.results.ResultsScreen
import pl.przeor.photocleaner.ui.results.ResultsViewModel
import pl.przeor.photocleaner.ui.start.AppFunction
import pl.przeor.photocleaner.ui.start.AppStartScreen

object Routes {
    /** The screen the app opens with: a choice between its functions. */
    const val START = "start"
    const val DUPLICATES = "duplicates"
    const val RESULTS = "results"
    const val GEO = "geo"
    const val TIMELINE = "timeline"
    const val THUMBNAILS = "thumbnails"
}

/**
 * The view models live as long as their screens are on the back stack. Leaving a function for the
 * start screen ends it: what it found is gone, so no function ever shows what another one has
 * changed since.
 */
@Composable
fun AppNavGraph(container: AppContainer) {
    val navController = rememberNavController()
    val backToStart: () -> Unit = { navController.popBackStack(Routes.START, inclusive = false) }

    NavHost(navController = navController, startDestination = Routes.START) {
        composable(Routes.START) {
            AppStartScreen(
                settings = container.settingsStore,
                onOpen = { function ->
                    val route = when (function) {
                        AppFunction.DUPLICATES -> Routes.DUPLICATES
                        AppFunction.GEO -> Routes.GEO
                        AppFunction.TIMELINE -> Routes.TIMELINE
                        AppFunction.THUMBNAILS -> Routes.THUMBNAILS
                    }
                    navController.navigate(route) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.DUPLICATES) { entry ->
            val vm: HomeViewModel = viewModel { HomeViewModel(container) }
            HomeScreen(
                vm = vm,
                onShowResults = {
                    // Not from a screen that has been left and is still fading out: its scan is gone.
                    if (navController.currentBackStackEntry?.id == entry.id) navController.navigate(Routes.RESULTS) { launchSingleTop = true }
                },
                onBack = backToStart,
            )
        }
        composable(Routes.RESULTS) { entry ->
            // The scan belongs to the screen below this one, and so do its groups: they are the same when the user comes back.
            val below = remember(entry) { navController.getBackStackEntry(Routes.DUPLICATES) }
            val home: HomeViewModel = viewModel(below) { HomeViewModel(container) }
            val vm: ResultsViewModel = viewModel(below) { ResultsViewModel(container, home.engine) }
            ResultsScreen(vm = vm, onBack = { navController.popBackStack() })
        }
        composable(Routes.GEO) {
            GeoFinderApp(viewModel = viewModel(), onBack = backToStart)
        }
        composable(Routes.TIMELINE) {
            TimelineApp(viewModel = viewModel(), onBack = backToStart)
        }
        composable(Routes.THUMBNAILS) {
            ThumbnailsScreen(viewModel = viewModel(), onBack = backToStart)
        }
    }
}
