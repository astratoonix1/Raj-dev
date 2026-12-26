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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.hub.BracketSize
import com.example.hub.HubUiState
import com.example.hub.HubViewModel
import com.example.hub.LiveScoreboardState
import com.example.hub.SportType
import com.example.hub.TournamentBracket
import java.util.Locale

@Composable
fun ArenaBracketsTab(
    uiState: HubUiState,
    hubViewModel: HubViewModel,
    onAskAiForBracket: (SportType, Int) -> Unit,
    onOpenPosterStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sb = uiState.scoreboard
    var showEditMetaDialog by remember { mutableStateOf(false) }
    var showCreateBracketDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Multi-Sport Selector Strip
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "SELECT SPORT OR GAME",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SportType.entries.forEach { sport ->
                        val selected = sb.sport == sport
                        FilterChip(
                            selected = selected,
                            onClick = { hubViewModel.selectSport(sport) },
                            label = { Text(sport.shortLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
                            ),
                            modifier = Modifier.testTag("sport_chip_${sport.name.lowercase()}")
                        )
                    }
                }
            }
        }

        // Live Scoreboard Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sb.tournamentTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${sb.sport.displayName} · ${sb.venue}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        TextButton(onClick = { showEditMetaDialog = true }) {
                            Text("Edit Teams")
                        }
                        IconButton(
                            onClick = { hubViewModel.resetScoreboard() },
                            modifier = Modifier.testTag("reset_scoreboard_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Reset scoreboard",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Sport-Specific Live Scoreboard Controls
                    when (sb.sport) {
                        SportType.CRICKET -> CricketBoardControls(sb, hubViewModel)
                        SportType.FOOTBALL -> FootballBoardControls(sb, hubViewModel)
                        SportType.CHESS -> ChessBoardControls(sb, hubViewModel)
                        SportType.CARROM -> CarromBoardControls(sb, hubViewModel)
                        SportType.BADMINTON, SportType.TABLE_TENNIS -> RacketBoardControls(sb, hubViewModel)
                        SportType.KABADDI -> KabaddiBoardControls(sb, hubViewModel)
                        SportType.ESPORTS_1V1 -> EsportsRoomControls(sb, hubViewModel, context)
                        SportType.CUSTOM_GAME -> CustomGameBoardControls(sb, uiState, hubViewModel)
                    }

                    // Quick Action Row: Send Score directly to Poster Studio
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onOpenPosterStudio,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("send_score_to_studio_button")
                        ) {
                            Text("Generate Match Poster")
                        }
                    }
                }
            }
        }

        // Knockout Bracket Section (4 / 8 / 16 Players)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "KNOCKOUT BRACKETS (4 / 8 / 16)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onAskAiForBracket(sb.sport, 8) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("ai_suggest_bracket_button")
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("AI Seed", style = MaterialTheme.typography.labelMedium)
                    }
                    Button(
                        onClick = { showCreateBracketDialog = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("new_bracket_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Saved Bracket Selector Chips
        if (uiState.vault.brackets.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.vault.brackets.forEach { b ->
                        val selected = uiState.activeBracket?.id == b.id
                        FilterChip(
                            selected = selected,
                            onClick = { hubViewModel.selectBracket(b.id) },
                            label = { Text("${b.title} (${b.size}P)") }
                        )
                    }
                }
            }
        }

        // Active Bracket Viewer
        item {
            val activeBracket = uiState.activeBracket
            if (activeBracket == null) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.EmojiEvents,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No tournament brackets yet. Tap New to create a 4, 8, or 16-player knockout bracket.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                KnockoutBracketCard(
                    bracket = activeBracket,
                    onAdvanceWinner = { matchId, winner ->
                        hubViewModel.advanceWinner(activeBracket.id, matchId, winner)
                    },
                    onDelete = { hubViewModel.deleteBracket(activeBracket.id) }
                )
            }
        }
    }

    if (showEditMetaDialog) {
        EditMatchMetaDialog(
            scoreboard = sb,
            onDismiss = { showEditMetaDialog = false },
            onSave = { title, venue, tA, tB ->
                hubViewModel.updateMatchMeta(title, venue, tA, tB)
                showEditMetaDialog = false
            }
        )
    }

    if (showCreateBracketDialog) {
        CreateBracketDialog(
            defaultSport = sb.sport,
            unlocked16 = uiState.vault.unlocks.unlocked16PlayerBrackets,
            onDismiss = { showCreateBracketDialog = false },
            onCreate = { title, sport, size, names ->
                hubViewModel.createBracket(title, sport, size, names)
                showCreateBracketDialog = false
            }
        )
    }
}

@Composable
private fun CricketBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (sb.isSuperOver) "${sb.teamA} · SUPER OVER" else sb.teamA,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = "${sb.scoreA} / ${sb.wicketsA}",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Overs: ${sb.cricketOversFormatted} / ${if (sb.isSuperOver) 1 else sb.maxOvers}  ·  Run Rate: ${sb.cricketRunRate}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Rule: ${sb.gullyRulePreset}" + if (sb.scoreB > 0) " · Target: ${sb.scoreB}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Scoring Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(0 to "Dot", 1 to "+1", 2 to "+2", 4 to "4", 6 to "6").forEach { (runs, label) ->
                FilledTonalButton(
                    onClick = { vm.addCricketRun(runs, countBall = true) },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(label, fontWeight = FontWeight.Bold)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { vm.addCricketRun(1, countBall = false) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) { Text("Wd/NB +1") }

            Button(
                onClick = { vm.addCricketWicket() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) { Text("WICKET") }

            OutlinedButton(
                onClick = { vm.toggleSuperOver() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) { Text(if (sb.isSuperOver) "Normal" else "Super Ov") }
        }

        // Box / Gully Presets
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                Triple(6, "Box Cricket (1-Hand 1-Tip Out)", "Box 6 Ov"),
                Triple(8, "Gully (Over-Fence Out)", "Gully 8 Ov"),
                Triple(10, "Tennis Ball 10 Overs", "10 Ov"),
                Triple(20, "T20 Standard Rules", "T20")
            ).forEach { (ov, rule, chipLabel) ->
                FilterChip(
                    selected = sb.maxOvers == ov && !sb.isSuperOver,
                    onClick = { vm.setCricketPreset(ov, rule) },
                    label = { Text(chipLabel) }
                )
            }
        }
    }
}

@Composable
private fun FootballBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    val mins = sb.footballElapsedSec / 60
    val secs = sb.footballElapsedSec % 60
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = sb.teamA,
            scoreA = "${sb.scoreA}",
            teamB = sb.teamB,
            scoreB = "${sb.scoreB}",
            centerBadge = "H${sb.footballHalf} · ${String.format(Locale.US, "%02d:%02d", mins, secs)}"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 1) }, modifier = Modifier.weight(1f)) {
                Text("+1 Goal A")
            }
            Button(onClick = { vm.toggleFootballTimer() }, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = if (sb.footballTimerRunning) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (sb.footballTimerRunning) "Pause" else "Start")
            }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 1) }, modifier = Modifier.weight(1f)) {
                Text("+1 Goal B")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { vm.addFootballCard(true, false) }, modifier = Modifier.weight(1f)) {
                Text("A Y:${sb.yellowCardsA}")
            }
            OutlinedButton(onClick = { vm.addFootballCard(true, true) }, modifier = Modifier.weight(1f)) {
                Text("A R:${sb.redCardsA}")
            }
            OutlinedButton(onClick = { vm.addFootballCard(false, false) }, modifier = Modifier.weight(1f)) {
                Text("B Y:${sb.yellowCardsB}")
            }
            OutlinedButton(onClick = { vm.addFootballCard(false, true) }, modifier = Modifier.weight(1f)) {
                Text("B R:${sb.redCardsB}")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = sb.footballHalf == 1, onClick = { vm.switchFootballHalf(1) }, label = { Text("1st Half") })
            FilterChip(selected = sb.footballHalf == 2, onClick = { vm.switchFootballHalf(2) }, label = { Text("2nd Half") })
            FilterChip(selected = sb.penaltyMode, onClick = { vm.togglePenaltyShootout() }, label = { Text("Penalties") })
        }

        if (sb.penaltyMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(onClick = { vm.addPenaltyGoal(true) }, modifier = Modifier.weight(1f)) {
                    Text("Pen A: ${sb.penaltiesA} (+1)")
                }
                FilledTonalButton(onClick = { vm.addPenaltyGoal(false) }, modifier = Modifier.weight(1f)) {
                    Text("Pen B: ${sb.penaltiesB} (+1)")
                }
            }
        }
    }
}

@Composable
private fun ChessBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = { vm.tapChessClock(1) },
                color = if (sb.chessActiveSide == 1) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, if (sb.chessActiveSide == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                modifier = Modifier.weight(1f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("WHITE · ${sb.teamA}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(
                        text = formatClock(sb.chessClockASec),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text("Pts: ${String.format(Locale.US, "%.1f", sb.chessPointsA)}", style = MaterialTheme.typography.labelSmall)
                }
            }
            Surface(
                onClick = { vm.tapChessClock(2) },
                color = if (sb.chessActiveSide == 2) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, if (sb.chessActiveSide == 2) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline),
                modifier = Modifier.weight(1f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("BLACK · ${sb.teamB}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(
                        text = formatClock(sb.chessClockBSec),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text("Pts: ${String.format(Locale.US, "%.1f", sb.chessPointsB)}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = sb.chessPresetLabel == "Rapid 10+0", onClick = { vm.setChessPreset("Rapid 10+0", 600, 0) }, label = { Text("Rapid 10+0") })
            FilterChip(selected = sb.chessPresetLabel == "Blitz 5+0", onClick = { vm.setChessPreset("Blitz 5+0", 300, 0) }, label = { Text("Blitz 5+0") })
            FilterChip(selected = sb.chessPresetLabel == "Bullet 3+2", onClick = { vm.setChessPreset("Bullet 3+2", 180, 2) }, label = { Text("3+2") })
            if (sb.chessActiveSide != 0) {
                OutlinedButton(onClick = { vm.pauseChessClock() }) { Text("Pause") }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilledTonalButton(onClick = { vm.recordChessResult("A") }, modifier = Modifier.weight(1f)) { Text("White Win") }
            OutlinedButton(onClick = { vm.recordChessResult("D") }, modifier = Modifier.weight(1f)) { Text("Draw ½") }
            FilledTonalButton(onClick = { vm.recordChessResult("B") }, modifier = Modifier.weight(1f)) { Text("Black Win") }
        }
    }
}

@Composable
private fun CarromBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = sb.teamA,
            scoreA = "${sb.scoreA}",
            teamB = sb.teamB,
            scoreB = "${sb.scoreB}",
            centerBadge = "Board #${sb.carromBoardNumber} · ${if (sb.carromDoubles) "Doubles" else "Singles"}"
        )
        Text(
            text = "Queen Status: ${sb.carromQueenStatus} (Target: 25 pts)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 1) }, modifier = Modifier.weight(1f)) { Text("+1 A") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 3) }, modifier = Modifier.weight(1f)) { Text("+3 A") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 1) }, modifier = Modifier.weight(1f)) { Text("+1 B") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 3) }, modifier = Modifier.weight(1f)) { Text("+3 B") }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { vm.updateCarromQueen("Covered by ${sb.teamA} (+3)", awardBonusToA = true) }) {
                Text("Queen Cover A (+3)")
            }
            OutlinedButton(onClick = { vm.updateCarromQueen("Covered by ${sb.teamB} (+3)", awardBonusToA = false) }) {
                Text("Queen Cover B (+3)")
            }
            OutlinedButton(onClick = { vm.nextCarromBoard() }) { Text("Next Board") }
            OutlinedButton(onClick = { vm.toggleCarromMode() }) { Text(if (sb.carromDoubles) "Singles" else "Doubles") }
        }
    }
}

@Composable
private fun RacketBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    val target = if (sb.sport == SportType.BADMINTON) 21 else 11
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = "${sb.teamA} (Sets ${sb.setsWonA})",
            scoreA = "${sb.scoreA}",
            teamB = "${sb.teamB} (Sets ${sb.setsWonB})",
            scoreB = "${sb.scoreB}",
            centerBadge = if (sb.deuceActive) "DEUCE · Win by 2" else "Set ${sb.currentSetNumber} · To $target"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(onClick = { vm.addRacketPoint(true) }, modifier = Modifier.weight(1f)) {
                Text("+1 Point ${sb.teamA}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = { vm.addRacketPoint(false) }, modifier = Modifier.weight(1f)) {
                Text("+1 Point ${sb.teamB}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun KabaddiBoardControls(sb: LiveScoreboardState, vm: HubViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = sb.teamA,
            scoreA = "${sb.scoreA}",
            teamB = sb.teamB,
            scoreB = "${sb.scoreB}",
            centerBadge = "RAID CLOCK: ${sb.raidTimerSec}s"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = { vm.toggleRaidTimer() }, modifier = Modifier.weight(1f)) {
                Text(if (sb.raidTimerRunning) "Pause Raid" else "Start 30s Raid")
            }
            OutlinedButton(onClick = { vm.resetRaidTimer() }) { Text("Reset 30s") }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 1) }, modifier = Modifier.weight(1f)) { Text("A +1") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 2) }, modifier = Modifier.weight(1f)) { Text("A +2") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 1) }, modifier = Modifier.weight(1f)) { Text("B +1") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 2) }, modifier = Modifier.weight(1f)) { Text("B +2") }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { vm.recordEmptyRaid(true) }, modifier = Modifier.weight(1f)) {
                Text("A Empty (${sb.emptyRaidsA}/2)")
            }
            OutlinedButton(onClick = { vm.recordEmptyRaid(false) }, modifier = Modifier.weight(1f)) {
                Text("B Empty (${sb.emptyRaidsB}/2)")
            }
        }
    }
}

@Composable
private fun EsportsRoomControls(sb: LiveScoreboardState, vm: HubViewModel, context: Context) {
    var gameName by remember(sb.roomGameName) { mutableStateOf(sb.roomGameName) }
    var roomId by remember(sb.roomId) { mutableStateOf(sb.roomId) }
    var roomPass by remember(sb.roomPassword) { mutableStateOf(sb.roomPassword) }
    var mapPreset by remember(sb.roomMapPreset) { mutableStateOf(sb.roomMapPreset) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = sb.teamA,
            scoreA = "${sb.scoreA}",
            teamB = sb.teamB,
            scoreB = "${sb.scoreB}",
            centerBadge = sb.roomGameName
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, 1) }, modifier = Modifier.weight(1f)) { Text("+1 Round A") }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, 1) }, modifier = Modifier.weight(1f)) { Text("+1 Round B") }
        }

        OutlinedTextField(
            value = gameName,
            onValueChange = {
                gameName = it
                vm.updateEsportsRoom(it, roomId, roomPass, mapPreset)
            },
            label = { Text("Game & Mode (e.g. BGMI / Free Fire 1v1)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = roomId,
                onValueChange = {
                    roomId = it
                    vm.updateEsportsRoom(gameName, it, roomPass, mapPreset)
                },
                label = { Text("Room ID") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = roomPass,
                onValueChange = {
                    roomPass = it
                    vm.updateEsportsRoom(gameName, roomId, it, mapPreset)
                },
                label = { Text("Password") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    val text = "Room ID: ${sb.roomId} | Pass: ${sb.roomPassword} (${sb.roomGameName})"
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Custom Room", text))
                    Toast.makeText(context, "Copied Room ID & Password!", Toast.LENGTH_SHORT).show()
                },
                enabled = sb.roomId.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy Room")
            }
            FilledTonalButton(
                onClick = { vm.saveActiveRoomToVault() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save to Vault")
            }
        }
    }
}

@Composable
private fun CustomGameBoardControls(sb: LiveScoreboardState, uiState: HubUiState, vm: HubViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TwoTeamScoreHeader(
            teamA = sb.teamA,
            scoreA = "${sb.scoreA}",
            teamB = sb.teamB,
            scoreB = "${sb.scoreB}",
            centerBadge = "Target ${sb.customTargetScore} · ${formatClock(sb.customTimerSec)}"
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { vm.adjustGenericScore(true, sb.customPointStep) }, modifier = Modifier.weight(1f)) {
                Text("+${sb.customPointStep} A")
            }
            Button(onClick = { vm.toggleCustomTimer() }, modifier = Modifier.weight(1f)) {
                Text(if (sb.customTimerRunning) "Pause" else "Timer")
            }
            FilledTonalButton(onClick = { vm.adjustGenericScore(false, sb.customPointStep) }, modifier = Modifier.weight(1f)) {
                Text("+${sb.customPointStep} B")
            }
        }
        if (uiState.vault.customGames.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                uiState.vault.customGames.forEach { g ->
                    FilterChip(
                        selected = sb.activeCustomGameId == g.id,
                        onClick = { vm.applyCustomGameToArena(g) },
                        label = { Text(g.name) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TwoTeamScoreHeader(
    teamA: String,
    scoreA: String,
    teamB: String,
    scoreB: String,
    centerBadge: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = centerBadge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text(teamA, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(scoreA, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                }
                Text("VS", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text(teamB, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(scoreB, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
    }
}

@Composable
private fun KnockoutBracketCard(
    bracket: TournamentBracket,
    onAdvanceWinner: (matchId: String, winner: String) -> Unit,
    onDelete: () -> Unit
) {
    val rounds = bracket.matches.groupBy { it.roundIndex }.toSortedMap()
    val maxRound = rounds.keys.maxOrNull() ?: 0

    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bracket.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${bracket.sport.displayName} · ${bracket.size}-Player Knockout" +
                            if (bracket.champion.isNotBlank()) " · Champion: ${bracket.champion}" else " · Tap a player to advance",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (bracket.champion.isNotBlank()) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete bracket", tint = MaterialTheme.colorScheme.error)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                rounds.forEach { (roundIdx, matches) ->
                    val roundName = when (maxRound - roundIdx) {
                        0 -> "FINAL"
                        1 -> "SEMIFINALS"
                        2 -> "QUARTERFINALS"
                        else -> "ROUND ${roundIdx + 1}"
                    }
                    Column(
                        modifier = Modifier.width(190.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = roundName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        matches.sortedBy { it.matchIndex }.forEach { match ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                            ) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    BracketSlotButton(
                                        name = match.playerA,
                                        isWinner = match.winner == match.playerA && match.playerA != "TBD",
                                        onClick = { onAdvanceWinner(match.id, match.playerA) }
                                    )
                                    BracketSlotButton(
                                        name = match.playerB,
                                        isWinner = match.winner == match.playerB && match.playerB != "TBD",
                                        onClick = { onAdvanceWinner(match.id, match.playerB) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BracketSlotButton(name: String, isWinner: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = name != "TBD",
        color = if (isWinner) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (isWinner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = if (isWinner) "★ $name" else name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isWinner) FontWeight.Bold else FontWeight.Normal,
            color = if (isWinner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun EditMatchMetaDialog(
    scoreboard: LiveScoreboardState,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit
) {
    var title by remember { mutableStateOf(scoreboard.tournamentTitle) }
    var venue by remember { mutableStateOf(scoreboard.venue) }
    var teamA by remember { mutableStateOf(scoreboard.teamA) }
    var teamB by remember { mutableStateOf(scoreboard.teamB) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Match Details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Tournament Name") }, singleLine = true)
                OutlinedTextField(value = venue, onValueChange = { venue = it }, label = { Text("Venue / Arena") }, singleLine = true)
                OutlinedTextField(value = teamA, onValueChange = { teamA = it }, label = { Text("Team / Player A") }, singleLine = true)
                OutlinedTextField(value = teamB, onValueChange = { teamB = it }, label = { Text("Team / Player B") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = { onSave(title, venue, teamA, teamB) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun CreateBracketDialog(
    defaultSport: SportType,
    unlocked16: Boolean,
    onDismiss: () -> Unit,
    onCreate: (String, SportType, BracketSize, List<String>) -> Unit
) {
    var title by remember { mutableStateOf("${defaultSport.displayName} Cup") }
    var selectedSize by remember { mutableStateOf(BracketSize.FOUR) }
    var namesInput by remember { mutableStateOf("Team 1\nTeam 2\nTeam 3\nTeam 4") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Knockout Bracket") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Tournament Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BracketSize.entries.forEach { sz ->
                        val locked = sz.requiresRewardUnlock && !unlocked16
                        FilterChip(
                            selected = selectedSize == sz,
                            onClick = { selectedSize = sz },
                            leadingIcon = if (locked) {
                                { Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp)) }
                            } else null,
                            label = { Text("${sz.count}P") }
                        )
                    }
                }
                OutlinedTextField(
                    value = namesInput,
                    onValueChange = { namesInput = it },
                    label = { Text("Players / Teams (one per line)") },
                    minLines = 4,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val lines = namesInput.lines().map { it.trim() }.filter { it.isNotBlank() }
                onCreate(title, defaultSport, selectedSize, lines)
            }) {
                Text(if (selectedSize == BracketSize.SIXTEEN && !unlocked16) "Unlock 16P" else "Create")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun formatClock(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60)
}
