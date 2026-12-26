package com.example.hub.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.hub.BracketSize
import com.example.hub.HubViewModel
import com.example.hub.SportType
import kotlinx.coroutines.launch

@Composable
fun GamesHubScreen(
    hubViewModel: HubViewModel,
    onAskOnlineAi: suspend (prompt: String) -> Result<String>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by hubViewModel.uiState.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showAiDialog by remember { mutableStateOf(false) }
    var aiPromptInput by remember { mutableStateOf("") }
    var aiTargetSport by remember { mutableStateOf(SportType.CRICKET) }
    var aiIsLoading by remember { mutableStateOf(false) }
    var aiReplyText by remember { mutableStateOf("") }
    var aiErrorText by remember { mutableStateOf<String?>(null) }

    // Zero-permission JSON Backup Export (Android Storage Access Framework)
    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val json = hubViewModel.buildExportJson()
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                hubViewModel.showNotice("Exported Hub backup JSON successfully!")
            } catch (e: Exception) {
                hubViewModel.showNotice("Export failed: ${e.localizedMessage}")
            }
        }
    }

    // Zero-permission JSON Backup Import (Android Storage Access Framework)
    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                    it.readText()
                }.orEmpty()
                hubViewModel.importBackupJson(raw)
            } catch (e: Exception) {
                hubViewModel.showNotice("Import failed: ${e.localizedMessage}")
            }
        }
    }

    val runOnlineAiRequest: (SportType, String) -> Unit = { sport, prompt ->
        aiTargetSport = sport
        aiPromptInput = prompt
        aiReplyText = ""
        aiErrorText = null
        showAiDialog = true
        aiIsLoading = true
        scope.launch {
            val res = onAskOnlineAi(prompt)
            aiIsLoading = false
            res.onSuccess { text -> aiReplyText = text }
                .onFailure { err -> aiErrorText = err.localizedMessage ?: "AI is offline. Local Hub tools still work 100% offline." }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Hub Header Bar
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("games_hub_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Games, Tournaments & Notes Hub",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Offline Arena · Local JSON Vault · Canvas Poster Studio",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            aiTargetSport = uiState.scoreboard.sport
                            aiPromptInput = ""
                            aiReplyText = ""
                            aiErrorText = null
                            showAiDialog = true
                        },
                        modifier = Modifier.testTag("hub_open_ai_helper_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Ask Raj Dev AI",
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    }
                    IconButton(
                        onClick = { exportJsonLauncher.launch("rajdev_games_hub_backup.json") },
                        modifier = Modifier.testTag("hub_export_json_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Upload,
                            contentDescription = "Export JSON backup",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { importJsonLauncher.launch(arrayOf("application/json", "text/plain")) },
                        modifier = Modifier.testTag("hub_import_json_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = "Import JSON backup",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // 3 Dedicated Hub Tabs
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Filled.EmojiEvents, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        text = { Text("Arena", maxLines = 1) },
                        modifier = Modifier.testTag("hub_tab_arena")
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        text = { Text("Notes Vault", maxLines = 1) },
                        modifier = Modifier.testTag("hub_tab_notes")
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Filled.Brush, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        text = { Text("Poster Studio", maxLines = 1) },
                        modifier = Modifier.testTag("hub_tab_studio")
                    )
                }
            }
        }

        // Transient Status Banner
        AnimatedVisibility(visible = !uiState.statusNotice.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = uiState.statusNotice.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { hubViewModel.clearStatusNotice() },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Active Tab Body
        when (selectedTab) {
            0 -> ArenaBracketsTab(
                uiState = uiState,
                hubViewModel = hubViewModel,
                onAskAiForBracket = { sport, count ->
                    runOnlineAiRequest(
                        sport,
                        "Generate $count creative Indian & global team/player names for a ${sport.displayName} knockout tournament (one name per line, plain list only) plus 2 quick match rules."
                    )
                },
                onOpenPosterStudio = { selectedTab = 2 },
                modifier = Modifier.weight(1f)
            )

            1 -> NotesVaultTab(
                uiState = uiState,
                hubViewModel = hubViewModel,
                onAskAiStrategy = { sport, prompt -> runOnlineAiRequest(sport, prompt) },
                onSwitchToArena = { selectedTab = 0 },
                modifier = Modifier.weight(1f)
            )

            2 -> PosterStudioTab(
                uiState = uiState,
                hubViewModel = hubViewModel,
                modifier = Modifier.weight(1f)
            )
        }
    }

    // Online Live AI Helper Dialog (Creates Brackets / Saves Rules & Strategies straight into Vault)
    if (showAiDialog) {
        AlertDialog(
            onDismissRequest = { showAiDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Text("Raj Dev AI · Hub Assistant")
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = aiPromptInput,
                        onValueChange = { aiPromptInput = it },
                        label = { Text("Ask for brackets, rules, tactics or HUD tips") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = aiPromptInput.isNotBlank() && !aiIsLoading,
                        onClick = { runOnlineAiRequest(aiTargetSport, aiPromptInput.trim()) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (aiIsLoading) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Asking Raj Dev AI…")
                        } else {
                            Text("Ask AI Online")
                        }
                    }

                    if (!aiErrorText.isNullOrBlank()) {
                        Text(
                            text = aiErrorText.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (aiReplyText.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = aiReplyText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    hubViewModel.saveAiTextToVault(
                                        title = "${aiTargetSport.displayName} AI Strategy",
                                        sport = aiTargetSport,
                                        aiText = aiReplyText
                                    )
                                    showAiDialog = false
                                    selectedTab = 1
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Save Note")
                            }
                            TextButton(
                                onClick = {
                                    val candidateTeams = aiReplyText.lines()
                                        .map { it.replace(Regex("^[-*•0-9.)\\s]+"), "").trim() }
                                        .filter { it.length in 2..32 && !it.contains(":") }
                                        .take(8)
                                    val size = if (candidateTeams.size > 4) BracketSize.EIGHT else BracketSize.FOUR
                                    hubViewModel.createBracket(
                                        title = "AI ${aiTargetSport.displayName} Cup",
                                        sport = aiTargetSport,
                                        size = size,
                                        participantLines = candidateTeams
                                    )
                                    showAiDialog = false
                                    selectedTab = 0
                                }
                            ) {
                                Text("Make Bracket")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAiDialog = false }) { Text("Close") }
            }
        )
    }

    // Monetization Hook Dialog: AndroidBridge.showRewardedAd()
    uiState.pendingRewardedAd?.let { req ->
        AlertDialog(
            onDismissRequest = { hubViewModel.cancelRewardedAd() },
            title = { Text(req.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(req.description, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "AndroidBridge.showRewardedAd(\"${req.featureKey}\") hook triggered. Tap Unlock Now to complete reward callback.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { hubViewModel.completeRewardedAdUnlock() },
                    modifier = Modifier.testTag("confirm_reward_unlock_button")
                ) {
                    Text("Unlock Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { hubViewModel.cancelRewardedAd() }) { Text("Not Now") }
            }
        )
    }

    // Monetization Hook Dialog: AndroidBridge.showInterstitial()
    if (uiState.pendingInterstitial) {
        AlertDialog(
            onDismissRequest = { hubViewModel.dismissInterstitialHook() },
            title = { Text("Raj Dev Studio Sponsor") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Your match poster has been saved! This slot is wired to AndroidBridge.showInterstitial() for plug-and-play interstitial ad integration.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(4.dp))
                }
            },
            confirmButton = {
                Button(onClick = { hubViewModel.dismissInterstitialHook() }) { Text("Continue") }
            }
        )
    }
}
