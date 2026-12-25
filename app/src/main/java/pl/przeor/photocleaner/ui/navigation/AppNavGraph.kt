package pl.przeor.photocleaner.ui.navigation

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pl.przeor.photocleaner.di.AppContainer
import pl.przeor.photocleaner.di.RecoveredFiles
import pl.przeor.photocleaner.geo.GeoFinderViewModel
import pl.przeor.photocleaner.geo.ui.GeoFinderApp
import pl.przeor.photocleaner.thumbnails.ThumbnailsScreen
import pl.przeor.photocleaner.thumbnails.ThumbnailsViewModel
import pl.przeor.photocleaner.timeline.TimelineViewModel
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
 * [activityScope] holds the view models of Geo, Timeline and Thumbnails. They live as long as the activity,
 * not as long as their screen is open, so a scan or a half-done review is still there after a
 * look at the start screen or at another function. (Duplicates keeps its scan in [AppContainer].)
 */
@Composable
fun AppNavGraph(container: AppContainer, activityScope: ViewModelStoreOwner) {
    val navController = rememberNavController()
    val backToStart: () -> Unit = { navController.popBackStack(Routes.START, inclusive = false) }

    NavHost(navController = navController, startDestination = Routes.START) {
        composable(Routes.START) {
            AppStartScreen(
                onOpen = { function ->
                    val route = when (function) {
                        AppFunction.DUPLICATES -> Routes.DUPLICATES
                        AppFunction.GEO -> Routes.GEO
                        AppFunction.TIMELINE -> Routes.TIMELINE
                        AppFunction.THUMBNAILS -> Routes.THUMBNAILS
                    }
                    navController.navigate(route) { launchSingleTop = true }
                },
                // Counted once the start-up repairs are through: they may still be adding to them.
                rescuedCopies = {
                    withContext(Dispatchers.IO) {
                        container.startupRecovery.await()
                        RecoveredFiles.waiting(container.appContext).size
                    }
                },
                saveRescuedCopies = { folder -> withContext(Dispatchers.IO) { RecoveredFiles.exportTo(container.appContext, folder) } },
            )
        }
        composable(Routes.DUPLICATES) {
            val vm: HomeViewModel = viewModel { HomeViewModel(container) }
            HomeScreen(
                vm = vm,
                onShowResults = {
                    navController.navigate(Routes.RESULTS) { launchSingleTop = true }
                },
                onBack = backToStart,
            )
        }
        composable(Routes.RESULTS) {
            val vm: ResultsViewModel = viewModel { ResultsViewModel(container) }
            ResultsScreen(vm = vm, onBack = { navController.popBackStack() })
        }
        composable(Routes.GEO) {
            val vm: GeoFinderViewModel = viewModel(viewModelStoreOwner = activityScope)
            GeoFinderApp(viewModel = vm, onBack = backToStart)
        }
        composable(Routes.TIMELINE) {
            val vm: TimelineViewModel = viewModel(viewModelStoreOwner = activityScope)
            TimelineApp(viewModel = vm, onBack = backToStart)
        }
        composable(Routes.THUMBNAILS) {
            val vm: ThumbnailsViewModel = viewModel(viewModelStoreOwner = activityScope)
            ThumbnailsScreen(viewModel = vm, onBack = backToStart)
        }
    }
}
