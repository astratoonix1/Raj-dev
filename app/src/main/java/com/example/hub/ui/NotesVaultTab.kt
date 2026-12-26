package com.example.hub.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.hub.CustomGameRule
import com.example.hub.HubUiState
import com.example.hub.HubViewModel
import com.example.hub.NoteCategory
import com.example.hub.SportType
import com.example.hub.VaultNote

@Composable
fun NotesVaultTab(
    uiState: HubUiState,
    hubViewModel: HubViewModel,
    onAskAiStrategy: (SportType, String) -> Unit,
    onSwitchToArena: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showAddNoteDialog by remember { mutableStateOf(false) }
    var showCustomGameDialog by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<VaultNote?>(null) }

    val filteredNotes = remember(uiState.vault.notes, uiState.noteFilterCategory, uiState.noteSearchQuery) {
        val q = uiState.noteSearchQuery.trim().lowercase()
        uiState.vault.notes.filter { note ->
            val catMatch = uiState.noteFilterCategory == null || note.category == uiState.noteFilterCategory
            val qMatch = q.isBlank() ||
                note.title.lowercase().contains(q) ||
                note.content.lowercase().contains(q) ||
                note.sport.displayName.lowercase().contains(q) ||
                note.roomId.lowercase().contains(q)
            catMatch && qMatch
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Quick Actions Bar: Add Note, Custom Game Builder, AI Rules & Strategy
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        editingNote = null
                        showAddNoteDialog = true
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("add_vault_note_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Note")
                }
                FilledTonalButton(
                    onClick = { showCustomGameDialog = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("new_custom_game_button")
                ) {
                    Icon(Icons.Filled.SportsEsports, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Custom Game")
                }
            }
        }

        // Online AI Strategy & Rules Assistant Shortcut
        item {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AI Rules & Tactics Helper",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Ask Raj Dev AI to explain ${uiState.scoreboard.sport.displayName} rules or build tactics & save straight to your Vault.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            onAskAiStrategy(
                                uiState.scoreboard.sport,
                                "Give concise winning tactics, key scoring rules, and a tournament checklist for ${uiState.scoreboard.sport.displayName}."
                            )
                        },
                        modifier = Modifier.testTag("ai_strategy_vault_button")
                    ) {
                        Text("Ask AI")
                    }
                }
            }
        }

        // Search & Category Filter Chips
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = uiState.noteSearchQuery,
                    onValueChange = { hubViewModel.setNoteSearch(it) },
                    placeholder = { Text("Search notes, rules, HUD, or Room IDs…") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = uiState.noteFilterCategory == null,
                        onClick = { hubViewModel.setNoteFilter(null) },
                        label = { Text("All (${uiState.vault.notes.size})") }
                    )
                    NoteCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = uiState.noteFilterCategory == cat,
                            onClick = { hubViewModel.setNoteFilter(cat) },
                            label = { Text(cat.label) }
                        )
                    }
                }
            }
        }

        // Custom Games Section
        if (uiState.vault.customGames.isNotEmpty()) {
            item {
                Text(
                    text = "CUSTOM GAME BUILDER PRESETS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            items(uiState.vault.customGames, key = { it.id }) { rule ->
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = "+${rule.pointStep}/pt · Target ${rule.targetScore} · ${rule.timerSeconds}s",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (rule.rulesDescription.isNotBlank()) {
                                Text(
                                    text = rule.rulesDescription,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = {
                                hubViewModel.applyCustomGameToArena(rule)
                                onSwitchToArena()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play")
                        }
                        IconButton(onClick = { hubViewModel.deleteCustomGame(rule.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete custom game", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        // Notes List
        item {
            Text(
                text = "GAME LOGIC, HUD & NOTES VAULT",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (filteredNotes.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No matching notes in your Vault yet. Tap New Note or Ask AI to create one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(filteredNotes, key = { it.id }) { note ->
                VaultNoteCard(
                    note = note,
                    onEdit = {
                        editingNote = note
                        showAddNoteDialog = true
                    },
                    onCopyRoom = {
                        val text = "Room ID: ${note.roomId} | Pass: ${note.roomPassword}"
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Room Vault", text))
                        Toast.makeText(context, "Copied Room ID & Password!", Toast.LENGTH_SHORT).show()
                    },
                    onDelete = { hubViewModel.deleteNote(note.id) }
                )
            }
        }
    }

    if (showAddNoteDialog) {
        NoteEditorDialog(
            initial = editingNote,
            defaultSport = uiState.scoreboard.sport,
            onDismiss = { showAddNoteDialog = false },
            onSave = { saved ->
                hubViewModel.addOrUpdateNote(saved)
                showAddNoteDialog = false
            }
        )
    }

    if (showCustomGameDialog) {
        CustomGameBuilderDialog(
            onDismiss = { showCustomGameDialog = false },
            onSave = { rule ->
                hubViewModel.addCustomGame(rule)
                showCustomGameDialog = false
            }
        )
    }
}

@Composable
private fun VaultNoteCard(
    note: VaultNote,
    onEdit: () -> Unit,
    onCopyRoom: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onEdit,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${note.category.label.uppercase()} · ${note.sport.shortLabel.uppercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = note.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete note", tint = MaterialTheme.colorScheme.error)
                }
            }

            if (note.roomId.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Room ID: ${note.roomId}  |  Pass: ${note.roomPassword.ifBlank { "None" }}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onCopyRoom, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy room", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (note.content.isNotBlank()) {
                Text(
                    text = note.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun NoteEditorDialog(
    initial: VaultNote?,
    defaultSport: SportType,
    onDismiss: () -> Unit,
    onSave: (VaultNote) -> Unit
) {
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var category by remember { mutableStateOf(initial?.category ?: NoteCategory.RULES) }
    var sport by remember { mutableStateOf(initial?.sport ?: defaultSport) }
    var content by remember { mutableStateOf(initial?.content ?: "") }
    var roomId by remember { mutableStateOf(initial?.roomId ?: "") }
    var roomPass by remember { mutableStateOf(initial?.roomPassword ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Vault Note" else "Edit Vault Note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    NoteCategory.entries.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c }, label = { Text(c.label) })
                    }
                }
                if (category == NoteCategory.ROOM_VAULT || category == NoteCategory.SENSITIVITY_HUD) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = roomId, onValueChange = { roomId = it }, label = { Text("Room ID") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = roomPass, onValueChange = { roomPass = it }, label = { Text("Pass") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Rules, tactics, sensitivity or notes") },
                    minLines = 4,
                    maxLines = 6
                )
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank(),
                onClick = {
                    onSave(
                        (initial ?: VaultNote(title = title.trim(), category = category, sport = sport, content = content.trim()))
                            .copy(
                                title = title.trim(),
                                category = category,
                                sport = sport,
                                content = content.trim(),
                                roomId = roomId.trim(),
                                roomPassword = roomPass.trim()
                            )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun CustomGameBuilderDialog(
    onDismiss: () -> Unit,
    onSave: (CustomGameRule) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var teamA by remember { mutableStateOf("Team A") }
    var teamB by remember { mutableStateOf("Team B") }
    var stepStr by remember { mutableStateOf("1") }
    var targetStr by remember { mutableStateOf("15") }
    var timerStr by remember { mutableStateOf("300") }
    var desc by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom Game Builder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Game Name (e.g. Kho-Kho, Ludo Cup)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = teamA, onValueChange = { teamA = it }, label = { Text("Side A") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = teamB, onValueChange = { teamB = it }, label = { Text("Side B") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = stepStr, onValueChange = { stepStr = it }, label = { Text("+Pts") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = targetStr, onValueChange = { targetStr = it }, label = { Text("Target") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = timerStr, onValueChange = { timerStr = it }, label = { Text("Sec") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Custom Scoring Logic & Rules") }, minLines = 3, maxLines = 4)
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(
                        CustomGameRule(
                            name = name.trim(),
                            teamALabel = teamA.trim().ifBlank { "Team A" },
                            teamBLabel = teamB.trim().ifBlank { "Team B" },
                            pointStep = stepStr.toIntOrNull()?.coerceIn(1, 100) ?: 1,
                            targetScore = targetStr.toIntOrNull()?.coerceIn(1, 999) ?: 15,
                            timerSeconds = timerStr.toIntOrNull()?.coerceIn(10, 7200) ?: 300,
                            rulesDescription = desc.trim()
                        )
                    )
                }
            ) { Text("Create Game") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
