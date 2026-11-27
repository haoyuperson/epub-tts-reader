package com.tingshu.reader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.tingshu.reader.ui.reader.ReaderScreen
import com.tingshu.reader.ui.shelf.ShelfScreen
import com.tingshu.reader.ui.shelf.ShelfViewModel
import com.tingshu.reader.ui.theme.TingshuTheme

class MainActivity : ComponentActivity() {

    private val shelfViewModel: ShelfViewModel by viewModels()

    /** Book to open once the UI is ready, e.g. when launched from the playback notification. */
    private var pendingOpenBook by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            TingshuTheme {
                val navController = rememberNavController()
                LaunchedEffect(pendingOpenBook) {
                    pendingOpenBook?.let { id ->
                        pendingOpenBook = null
                        navController.navigate(Routes.reader(id)) { launchSingleTop = true }
                    }
                }
                NavHost(navController = navController, startDestination = Routes.SHELF) {
                    composable(Routes.SHELF) {
                        ShelfScreen(
                            viewModel = shelfViewModel,
                            onOpenBook = { id -> navController.navigate(Routes.reader(id)) },
                            onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                        )
                    }
                    composable(
                        Routes.READER,
                        arguments = listOf(navArgument("bookId") { type = NavType.LongType }),
                    ) {
                        ReaderScreen(
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                        )
                    }
                    composable(Routes.SETTINGS) {
                        com.tingshu.reader.ui.settings.SettingsScreen(onBack = { navController.popBackStack() })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val data: Uri? = intent.data
        when {
            intent.action == Intent.ACTION_VIEW && data != null -> shelfViewModel.import(data, openAfterImport = true)
            intent.hasExtra(EXTRA_BOOK_ID) -> pendingOpenBook = intent.getLongExtra(EXTRA_BOOK_ID, 0L)
        }
    }

    companion object {
        const val EXTRA_BOOK_ID = "com.tingshu.reader.extra.BOOK_ID"
    }
}

object Routes {
    const val SHELF = "shelf"
    const val READER = "reader/{bookId}"
    const val SETTINGS = "settings"
    fun reader(bookId: Long) = "reader/$bookId"
}
