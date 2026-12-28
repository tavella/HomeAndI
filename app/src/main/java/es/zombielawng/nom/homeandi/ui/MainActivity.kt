package es.zombielawng.nom.homeandi.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import es.zombielawng.nom.homeandi.BuildConfig
import es.zombielawng.nom.homeandi.HomeAndIApplication
import es.zombielawng.nom.homeandi.ui.chat.ChatScreen
import es.zombielawng.nom.homeandi.ui.chat.ChatViewModel
import es.zombielawng.nom.homeandi.ui.settings.SettingsScreen
import es.zombielawng.nom.homeandi.ui.settings.SettingsViewModel
import es.zombielawng.nom.homeandi.ui.theme.HomeAndITheme
import es.zombielawng.nom.homeandi.ui.trash.DeletedChatsScreen
import es.zombielawng.nom.homeandi.ui.trash.TrashViewModel

class MainActivity : ComponentActivity() {

    private val chatViewModel: ChatViewModel by viewModels {
        val app = application as HomeAndIApplication
        ChatViewModel.Factory(app, app.repository, app.preferencesManager, app.presetsRepository)
    }

    private val settingsViewModel: SettingsViewModel by viewModels {
        val app = application as HomeAndIApplication
        SettingsViewModel.Factory(app.preferencesManager, app.repository, app.presetsRepository, app)
    }

    private val trashViewModel: TrashViewModel by viewModels {
        val app = application as HomeAndIApplication
        TrashViewModel.Factory(app)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 1.5: privacy shield — blocks screenshots, screen recording
        // and the app-switcher preview of chat content. Debug builds skip
        // this so screenshots stay possible during development.
        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        enableEdgeToEdge()
        val preferencesManager = (application as HomeAndIApplication).preferencesManager

        setContent {
            val themeMode by preferencesManager.themeModeFlow.collectAsState(initial = preferencesManager.getThemeModeSync())

            HomeAndITheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // Phase 5.5: real first-run setup gate — a fresh install
                    // (no saved connection, nothing skipped) lands on the
                    // setup-mode Settings screen instead of Chat.
                    var currentScreen by remember {
                        mutableStateOf(
                            if (preferencesManager.hasConfiguredConnectionSync()) Screen.Chat
                            else Screen.InitialSetup
                        )
                    }

                    when (currentScreen) {
                        Screen.Chat -> {
                            ChatScreen(
                                viewModel = chatViewModel,
                                onOpenSettings = { currentScreen = Screen.Settings }
                            )
                        }
                        Screen.InitialSetup -> {
                            SettingsScreen(
                                viewModel = settingsViewModel,
                                onBack = { currentScreen = Screen.Chat },
                                isInitialSetup = true,
                                onSetupComplete = { currentScreen = Screen.Chat }
                            )
                        }
                        Screen.Settings -> {
                            SettingsScreen(
                                viewModel = settingsViewModel,
                                onBack = { currentScreen = Screen.Chat },
                                onOpenDeletedChats = { currentScreen = Screen.DeletedChats },
                                onOpenMcpServers = { currentScreen = Screen.McpServers }
                            )
                        }
                        Screen.DeletedChats -> {
                            DeletedChatsScreen(
                                viewModel = trashViewModel,
                                onBack = { currentScreen = Screen.Settings }
                            )
                        }
                        Screen.McpServers -> {
                            val app = application as HomeAndIApplication
                            val mcpServersViewModel: es.zombielawng.nom.homeandi.ui.settings.McpServersViewModel =
                                androidx.lifecycle.viewmodel.compose.viewModel {
                                    es.zombielawng.nom.homeandi.ui.settings.McpServersViewModel.create(app)
                                }
                            es.zombielawng.nom.homeandi.ui.settings.McpServersScreen(
                                viewModel = mcpServersViewModel,
                                onBack = { currentScreen = Screen.Settings }
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class Screen {
    Chat,
    InitialSetup,
    Settings,
    DeletedChats,
    McpServers
}
