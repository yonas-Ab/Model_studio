package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ScatterPlot
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.SaeViewModel
import com.example.ui.components.MemoryWarningDialog
import com.example.ui.navigation.RouteChat
import com.example.ui.navigation.RouteEmbeddings
import com.example.ui.navigation.RouteHome
import com.example.ui.navigation.RouteLora
import com.example.ui.navigation.RouteModels
import com.example.ui.navigation.RouteServer
import com.example.ui.navigation.RouteSettings
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.EmbeddingsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LoraScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.ServerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SaeModelStudioTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SaeModelStudioTheme {
                SaeModelStudioRoot()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaeModelStudioRoot(
    viewModel: SaeViewModel = viewModel()
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination

    val allModels by viewModel.allModels.collectAsStateWithLifecycle()
    val chatModels by viewModel.chatModels.collectAsStateWithLifecycle()
    val embeddingModels by viewModel.embeddingModels.collectAsStateWithLifecycle()
    val allLoras by viewModel.allLoras.collectAsStateWithLifecycle()
    val allPresets by viewModel.allPresets.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConvId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val activeMessages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingAssistantText.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val serverLogs by viewModel.serverLogs.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeStatus.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val apiKeyStatus by viewModel.apiKeyStatus.collectAsStateWithLifecycle()
    val resources by viewModel.deviceResources.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val pendingWarning by viewModel.pendingLoadWarning.collectAsStateWithLifecycle()
    val hfFiles by viewModel.hfFiles.collectAsStateWithLifecycle()
    val hfLoading by viewModel.hfLoading.collectAsStateWithLifecycle()
    val embPlayground by viewModel.embeddingPlayground.collectAsStateWithLifecycle()
    val bannerMessage by viewModel.bannerMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showStudioDrawer by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(bannerMessage) {
        bannerMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    fun navigateTop(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val isInStudioSubScreen = currentDest?.hasRoute<RouteLora>() == true ||
        currentDest?.hasRoute<RouteEmbeddings>() == true ||
        currentDest?.hasRoute<RouteSettings>() == true

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier.navigationBarsPadding()
            ) {
                NavigationBarItem(
                    selected = currentDest?.hasRoute<RouteHome>() == true,
                    onClick = { navigateTop(RouteHome) },
                    icon = {
                        Icon(
                            if (currentDest?.hasRoute<RouteHome>() == true) Icons.Filled.Home else Icons.Outlined.Home,
                            contentDescription = "Home"
                        )
                    },
                    label = { Text("Home", maxLines = 1) },
                    modifier = Modifier.testTag("nav_home")
                )
                NavigationBarItem(
                    selected = currentDest?.hasRoute<RouteModels>() == true,
                    onClick = { navigateTop(RouteModels) },
                    icon = {
                        Icon(
                            if (currentDest?.hasRoute<RouteModels>() == true) Icons.Filled.Storage else Icons.Outlined.Storage,
                            contentDescription = "Models"
                        )
                    },
                    label = { Text("Models", maxLines = 1) },
                    modifier = Modifier.testTag("nav_models")
                )
                NavigationBarItem(
                    selected = currentDest?.hasRoute<RouteChat>() == true,
                    onClick = { navigateTop(RouteChat) },
                    icon = {
                        Icon(
                            if (currentDest?.hasRoute<RouteChat>() == true) Icons.AutoMirrored.Filled.Chat else Icons.AutoMirrored.Outlined.Chat,
                            contentDescription = "Chat"
                        )
                    },
                    label = { Text("Chat", maxLines = 1) },
                    modifier = Modifier.testTag("nav_chat")
                )
                NavigationBarItem(
                    selected = currentDest?.hasRoute<RouteServer>() == true,
                    onClick = { navigateTop(RouteServer) },
                    icon = {
                        Icon(
                            if (currentDest?.hasRoute<RouteServer>() == true) Icons.Filled.Dns else Icons.Outlined.Dns,
                            contentDescription = "API Server"
                        )
                    },
                    label = { Text("Server", maxLines = 1) },
                    modifier = Modifier.testTag("nav_server")
                )
                NavigationBarItem(
                    selected = isInStudioSubScreen,
                    onClick = { showStudioDrawer = true },
                    icon = {
                        Icon(
                            if (isInStudioSubScreen) Icons.Filled.Apps else Icons.Outlined.Apps,
                            contentDescription = "Studio Tools"
                        )
                    },
                    label = { Text("Studio", maxLines = 1) },
                    modifier = Modifier.testTag("nav_studio_tools")
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            NavHost(
                navController = navController,
                startDestination = RouteHome
            ) {
                composable<RouteHome> {
                    HomeScreen(
                        runtime = runtime,
                        server = serverState,
                        resources = resources,
                        prefs = prefs,
                        downloads = downloads,
                        onNavigateModels = { navigateTop(RouteModels) },
                        onNavigateChat = { navigateTop(RouteChat) },
                        onNavigateLora = { navigateTop(RouteLora) },
                        onNavigateEmbeddings = { navigateTop(RouteEmbeddings) },
                        onNavigateServer = { navigateTop(RouteServer) },
                        onNavigateSettings = { navigateTop(RouteSettings) },
                        onUnloadChatModel = viewModel::unloadChatModel,
                        onToggleServer = viewModel::toggleServer
                    )
                }

                composable<RouteModels> {
                    ModelsScreen(
                        allModels = allModels,
                        downloads = downloads,
                        runtime = runtime,
                        resources = resources,
                        importProgress = importProgress,
                        hfFiles = hfFiles,
                        hfLoading = hfLoading,
                        onImportUri = { uri -> viewModel.importModelFromUri(uri) },
                        onLoadChatModel = { m -> viewModel.loadChatModel(m) },
                        onUnloadChatModel = viewModel::unloadChatModel,
                        onLoadEmbeddingModel = viewModel::loadEmbeddingModel,
                        onUnloadEmbeddingModel = viewModel::unloadEmbeddingModel,
                        onUpdateModelMeta = viewModel::updateModelMetadata,
                        onDeleteModel = viewModel::deleteModel,
                        onInspectHfUrl = viewModel::inspectHuggingFaceOrUrl,
                        onStartDownload = viewModel::startDownload,
                        onPauseDownload = viewModel::pauseDownload,
                        onResumeDownload = viewModel::resumeDownload,
                        onCancelDownload = viewModel::cancelDownload,
                        onRemoveDownloadRecord = viewModel::removeDownloadRecord
                    )
                }

                composable<RouteChat> {
                    ChatScreen(
                        conversations = conversations,
                        activeConversationId = activeConvId,
                        messages = activeMessages,
                        streamingText = streamingText,
                        runtime = runtime,
                        chatModels = chatModels,
                        onSelectConversation = viewModel::selectConversation,
                        onCreateConversation = { viewModel.createNewConversation() },
                        onRenameConversation = viewModel::renameConversation,
                        onDeleteConversation = viewModel::deleteConversation,
                        onSendMessage = viewModel::sendUserMessage,
                        onStopGeneration = viewModel::stopGeneration,
                        onRegenerateLast = viewModel::regenerateLastResponse,
                        onEditAndResend = viewModel::editAndResendUserMessage,
                        onUpdateSampling = viewModel::updateConversationSettings,
                        onLoadModel = { m -> viewModel.loadChatModel(m) },
                        onNavigateModels = { navigateTop(RouteModels) }
                    )
                }

                composable<RouteLora> {
                    LoraScreen(
                        loras = allLoras,
                        chatModels = chatModels,
                        presets = allPresets,
                        runtime = runtime,
                        onImportLoraUri = { uri -> viewModel.importModelFromUri(uri, forceAsLora = true) },
                        onToggleEnabled = viewModel::toggleLoraEnabled,
                        onScaleChange = viewModel::updateLoraScale,
                        onAssociateModel = viewModel::associateLoraModel,
                        onApplyToActiveModel = viewModel::applyLorasToActiveModel,
                        onDeleteLora = viewModel::deleteLora,
                        onSavePreset = viewModel::saveCurrentModelPreset,
                        onApplyPreset = viewModel::applyModelPreset,
                        onDeletePreset = viewModel::deletePreset
                    )
                }

                composable<RouteEmbeddings> {
                    EmbeddingsScreen(
                        embeddingModels = embeddingModels,
                        runtime = runtime,
                        prefs = prefs,
                        playground = embPlayground,
                        onImportEmbeddingUri = { uri -> viewModel.importModelFromUri(uri, forceAsEmbedding = true) },
                        onLoadEmbeddingModel = viewModel::loadEmbeddingModel,
                        onUnloadEmbeddingModel = viewModel::unloadEmbeddingModel,
                        onUpdateOptions = viewModel::updateEmbeddingOptions,
                        onUpdateTexts = viewModel::updatePlaygroundTexts,
                        onRunEmbedding = viewModel::runEmbeddingPlayground
                    )
                }

                composable<RouteServer> {
                    ServerScreen(
                        serverState = serverState,
                        runtime = runtime,
                        prefs = prefs,
                        apiKeyStatus = apiKeyStatus,
                        logs = serverLogs,
                        onToggleServer = viewModel::toggleServer,
                        onUpdateServerSettings = viewModel::updateServerSettings,
                        onRevealKeyAfterAuth = viewModel::getApiKeyAfterDeviceAuth,
                        onRegenerateKey = viewModel::regenerateApiKey,
                        onRevokeKey = viewModel::revokeApiKey,
                        onClearLogs = viewModel::clearServerLogs,
                        onPostMessage = viewModel::postBanner
                    )
                }

                composable<RouteSettings> {
                    SettingsScreen(
                        prefs = prefs,
                        resources = resources,
                        runtime = runtime,
                        onApplyPreset = viewModel::applyPerformancePreset,
                        onUpdateEngineTuning = viewModel::updateEngineTuning,
                        onUpdateGuards = viewModel::updateGuards,
                        onUpdateDefaultSystemPrompt = viewModel::updateDefaultSystemPrompt,
                        onRefreshDiagnostics = viewModel::refreshDiagnostics,
                        onPostMessage = viewModel::postBanner
                    )
                }
            }
        }
    }

    if (showStudioDrawer) {
        ModalBottomSheet(
            onDismissRequest = { showStudioDrawer = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Studio Tools", style = MaterialTheme.typography.titleLarge)
                StudioSheetRow(
                    icon = Icons.Default.Extension,
                    title = "LoRA Adapters",
                    subtitle = "Import GGUF LoRA adapters, scales & model presets",
                    tag = "sheet_nav_lora",
                    onClick = {
                        showStudioDrawer = false
                        navigateTop(RouteLora)
                    }
                )
                StudioSheetRow(
                    icon = Icons.Default.ScatterPlot,
                    title = "Embedding Models",
                    subtitle = "Isolated embedding models, pooling & vector playground",
                    tag = "sheet_nav_embeddings",
                    onClick = {
                        showStudioDrawer = false
                        navigateTop(RouteEmbeddings)
                    }
                )
                StudioSheetRow(
                    icon = Icons.Default.Settings,
                    title = "Settings & Performance",
                    subtitle = "TECNO Pop 8 presets, threads, n_ctx, mmap & diagnostics",
                    tag = "sheet_nav_settings",
                    onClick = {
                        showStudioDrawer = false
                        navigateTop(RouteSettings)
                    }
                )
            }
        }
    }

    pendingWarning?.let { warning ->
        MemoryWarningDialog(
            modelName = warning.model.name,
            assessment = warning.assessment,
            onDismiss = viewModel::dismissLoadWarning,
            onForceLoad = {
                viewModel.loadChatModel(
                    model = warning.model,
                    force = true,
                    templateOverride = warning.templateOverride
                )
            }
        )
    }
}

@Composable
private fun StudioSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
