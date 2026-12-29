package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.code.CodeStudioScreen
import com.example.data.RajDevProfile
import com.example.hub.HubViewModel
import com.example.hub.ui.GamesHubScreen
import com.example.image.ImageStudioScreen
import com.example.music.SongStudioScreen
import com.example.ui.RajDevViewModel
import com.example.ui.components.VoiceSelectorSheet
import com.example.ui.screens.LiveAssistantScreen
import com.example.ui.screens.LiveTranslateScreen
import com.example.ui.screens.RajDevProfileScreen
import com.example.ui.theme.RajDevTheme

private enum class StudioDestination(
    val routeId: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    LIVE("live_assistant", R.string.nav_live, Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq),
    TRANSLATE("live_translate", R.string.nav_translate, Icons.Filled.Translate, Icons.Outlined.Translate),
    PROFILE("raj_dev_profile", R.string.nav_profile, Icons.Filled.Person, Icons.Outlined.Person)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModel, or Firebase call.
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            RajDevTheme(darkTheme = true) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Full-bleed Raj Dev Theme Wallpaper
                        Image(
                            painter = painterResource(id = R.drawable.img_rajdev_photo),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        // Subtle dark gradient scrim keeps the photo visible while ensuring crisp text contrast
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.56f),
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.80f)
                                        )
                                    )
                                )
                        )
                        RajDevAppRoot()
                    }
                }
            }
        }
    }
}

@Composable
private fun RajDevAppRoot(
    viewModel: RajDevViewModel = viewModel(),
    hubViewModel: HubViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val selectedVoice = RajDevProfile.findVoice(prefs.selectedVoiceId)

    var currentTab by rememberSaveable { mutableStateOf(StudioDestination.LIVE) }
    var showVoiceSheet by rememberSaveable { mutableStateOf(false) }
    var showGamesHub by rememberSaveable { mutableStateOf(false) }
    var showCodeStudio by rememberSaveable { mutableStateOf(false) }
    var showSongStudio by rememberSaveable { mutableStateOf(false) }
    var showImageStudio by rememberSaveable { mutableStateOf(false) }

    if (showGamesHub) {
        Scaffold(
            containerColor = ComposeColor.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            GamesHubScreen(
                hubViewModel = hubViewModel,
                onAskOnlineAi = { prompt -> viewModel.askHubAiOneShot(prompt) },
                onBack = { showGamesHub = false },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
        return
    }

    if (showCodeStudio) {
        Scaffold(
            containerColor = ComposeColor.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            CodeStudioScreen(
                isAiBusy = uiState.isCodeBusy,
                hasCustomApiToken = prefs.backupApiKey.isNotBlank(),
                onRequestAiAssist = { language, instruction, codeContext, projectMode ->
                    viewModel.assistCodeStudio(language, instruction, codeContext, projectMode)
                },
                onBack = { showCodeStudio = false },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
        return
    }

    if (showSongStudio) {
        Scaffold(
            containerColor = ComposeColor.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            SongStudioScreen(
                onGenerateLyrics = { prompt -> viewModel.askHubAiOneShot(prompt) },
                onBack = { showSongStudio = false },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
        return
    }

    if (showImageStudio) {
        Scaffold(
            containerColor = ComposeColor.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            ImageStudioScreen(
                hasCustomApiToken = prefs.backupApiKey.isNotBlank() || prefs.isRenderBackendActive,
                onGenerateImage = { prompt, style, aspectRatio, referenceImage ->
                    viewModel.generateNanoBananaImage(prompt, style, aspectRatio, referenceImage)
                },
                onBack = { showImageStudio = false },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
        return
    }

    // Support back navigation from secondary tabs cleanly back to Live Studio
    BackHandler(enabled = currentTab != StudioDestination.LIVE) {
        currentTab = StudioDestination.LIVE
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        if (useNavRail) {
            Scaffold(
                containerColor = ComposeColor.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        StudioDestination.entries.forEach { dest ->
                            val selected = currentTab == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = dest },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_${dest.routeId}")
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        StudioScreenContent(
                            currentTab = currentTab,
                            uiState = uiState,
                            selectedVoice = selectedVoice,
                            prefs = prefs,
                            viewModel = viewModel,
                            onSaveToVault = { text ->
                                hubViewModel.saveAiTextToVault(
                                    title = "Live AI Note",
                                    sport = hubViewModel.uiState.value.scoreboard.sport,
                                    aiText = text
                                )
                            },
                            onOpenVoiceSheet = { showVoiceSheet = true },
                            onOpenCodeStudio = { showCodeStudio = true },
                            onOpenSongStudio = { showSongStudio = true },
                            onOpenImageStudio = { showImageStudio = true },
                            modifier = Modifier.widthIn(max = 760.dp)
                        )
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = ComposeColor.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                        tonalElevation = 0.dp
                    ) {
                        StudioDestination.entries.forEach { dest ->
                            val selected = currentTab == dest
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = dest },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_${dest.routeId}")
                            )
                        }
                    }
                }
            ) { innerPadding ->
                StudioScreenContent(
                    currentTab = currentTab,
                    uiState = uiState,
                    selectedVoice = selectedVoice,
                    prefs = prefs,
                    viewModel = viewModel,
                    onSaveToVault = { text ->
                        hubViewModel.saveAiTextToVault(
                            title = "Live AI Note",
                            sport = hubViewModel.uiState.value.scoreboard.sport,
                            aiText = text
                        )
                    },
                    onOpenVoiceSheet = { showVoiceSheet = true },
                    onOpenCodeStudio = { showCodeStudio = true },
                    onOpenSongStudio = { showSongStudio = true },
                    onOpenImageStudio = { showImageStudio = true },
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }

    if (showVoiceSheet) {
        VoiceSelectorSheet(
            selectedVoice = selectedVoice,
            previewingVoiceId = uiState.previewingVoiceId,
            voiceError = uiState.voiceError,
            autoSpeakReplies = prefs.autoSpeakReplies,
            useCustomBackend = prefs.useCustomBackend,
            backupApiKey = prefs.backupApiKey,
            isTestingBackupKey = uiState.isTestingBackupKey,
            backupKeyStatus = uiState.backupKeyStatus,
            backupKeyOk = uiState.backupKeyOk,
            activeAlarmSummary = uiState.activeAlarmSummary,
            appUpdate = uiState.appUpdate,
            isCheckingUpdate = uiState.isCheckingUpdate,
            updateNotice = uiState.updateNotice,
            onAutoSpeakChange = viewModel::setAutoSpeak,
            onSelectVoice = { voice ->
                viewModel.selectVoice(voice)
                showVoiceSheet = false
            },
            onPreviewVoice = { voice -> viewModel.previewVoice(voice) },
            onOpenGamesHub = {
                viewModel.dismissVoiceError()
                showVoiceSheet = false
                showGamesHub = true
            },
            onOpenCodeStudio = {
                viewModel.dismissVoiceError()
                showVoiceSheet = false
                showCodeStudio = true
            },
            onOpenSongStudio = {
                viewModel.dismissVoiceError()
                showVoiceSheet = false
                showSongStudio = true
            },
            onOpenImageStudio = {
                viewModel.dismissVoiceError()
                showVoiceSheet = false
                showImageStudio = true
            },
            onSaveBackupApiKey = viewModel::testAndSaveBackupApiKey,
            onScheduleAlarm = viewModel::scheduleManualAlarm,
            onClearAlarm = viewModel::clearSavedAlarm,
            onCheckUpdate = viewModel::refreshAppUpdate,
            onClearAllLocalData = viewModel::clearAllLocalData,
            onDismiss = {
                viewModel.dismissVoiceError()
                viewModel.dismissUpdateNotice()
                showVoiceSheet = false
            }
        )
    }
}

@Composable
private fun StudioScreenContent(
    currentTab: StudioDestination,
    uiState: com.example.ui.RajDevUiState,
    selectedVoice: com.example.data.GeminiVoiceOption,
    prefs: com.example.data.UserStudioPreferences,
    viewModel: RajDevViewModel,
    onSaveToVault: (String) -> Unit,
    onOpenVoiceSheet: () -> Unit,
    onOpenCodeStudio: () -> Unit,
    onOpenSongStudio: () -> Unit,
    onOpenImageStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (currentTab) {
        StudioDestination.LIVE -> LiveAssistantScreen(
            uiState = uiState,
            selectedVoice = selectedVoice,
            onToggleLive = viewModel::toggleAssistantLive,
            onInterruptAndSpeak = viewModel::interruptModelAndListen,
            onToggleMute = viewModel::toggleMuteLive,
            onSetCameraEnabled = viewModel::setCameraEnabled,
            onToggleCameraLens = viewModel::toggleCameraLens,
            onCameraFrame = viewModel::onCameraFrameCaptured,
            onSnapAndAsk = viewModel::snapAndAnalyzeCamera,
            onAnalyzePhoto = viewModel::analyzePickedPhoto,
            onSendPrompt = { viewModel.sendAssistantPrompt(it) },
            onSpeakMessage = viewModel::speakMessage,
            onSaveToVault = onSaveToVault,
            onOpenVoiceSheet = onOpenVoiceSheet,
            onOpenImageStudio = onOpenImageStudio,
            onClearChat = viewModel::clearConversation,
            onDismissError = viewModel::dismissAssistantError,
            onDismissAlarmNotice = viewModel::dismissAlarmNotice,
            modifier = modifier
        )

        StudioDestination.TRANSLATE -> LiveTranslateScreen(
            uiState = uiState,
            selectedVoice = selectedVoice,
            onSourceLangChange = viewModel::setSourceLanguage,
            onTargetLangChange = viewModel::setTargetLanguage,
            onSwapLanguages = viewModel::swapTranslationLanguages,
            onInputChange = viewModel::updateTranslatorInput,
            onTranslateText = viewModel::translateCurrentText,
            onToggleLiveTranslator = viewModel::toggleTranslatorLive,
            onInterruptAndSpeak = viewModel::interruptModelAndListen,
            onSpeakTranslation = viewModel::speakTranslation,
            onOpenVoiceSheet = onOpenVoiceSheet,
            onDismissError = viewModel::dismissTranslatorError,
            modifier = modifier
        )

        StudioDestination.PROFILE -> RajDevProfileScreen(
            selectedVoice = selectedVoice,
            previewingVoiceId = uiState.previewingVoiceId,
            autoSpeakReplies = prefs.autoSpeakReplies,
            useCustomBackend = prefs.useCustomBackend,
            backendUrl = prefs.backendUrl,
            backendAccessKey = prefs.backendAccessKey,
            isTestingBackend = uiState.isTestingBackend,
            backendStatusMessage = uiState.backendStatusMessage,
            backendStatusOk = uiState.backendStatusOk,
            isSyncingMongoHistory = uiState.isSyncingMongoHistory,
            appUpdate = uiState.appUpdate,
            isCheckingUpdate = uiState.isCheckingUpdate,
            updateNotice = uiState.updateNotice,
            backupApiKey = prefs.backupApiKey,
            isTestingBackupKey = uiState.isTestingBackupKey,
            backupKeyStatus = uiState.backupKeyStatus,
            backupKeyOk = uiState.backupKeyOk,
            activeAlarmSummary = uiState.activeAlarmSummary,
            onSelectVoice = viewModel::selectVoice,
            onPreviewVoice = viewModel::previewVoice,
            onAutoSpeakChange = viewModel::setAutoSpeak,
            onSaveAndTestBackend = viewModel::saveAndTestBackend,
            onSyncMongoHistory = { viewModel.syncHistoryFromMongoDb() },
            onCheckUpdate = viewModel::refreshAppUpdate,
            onSaveBackupApiKey = viewModel::testAndSaveBackupApiKey,
            onOpenCodeStudio = onOpenCodeStudio,
            onOpenSongStudio = onOpenSongStudio,
            onOpenImageStudio = onOpenImageStudio,
            onScheduleAlarm = viewModel::scheduleManualAlarm,
            onClearAlarm = viewModel::clearSavedAlarm,
            modifier = modifier
        )
    }
}
