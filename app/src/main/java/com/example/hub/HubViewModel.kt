package com.example.hub

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

data class RewardedAdRequest(
    val featureKey: String,
    val title: String,
    val description: String
)

data class HubUiState(
    val scoreboard: LiveScoreboardState = LiveScoreboardState(),
    val vault: HubVaultSnapshot = HubVaultSnapshot(),
    val selectedBracketId: String? = null,
    val noteFilterCategory: NoteCategory? = null,
    val noteSearchQuery: String = "",
    val statusNotice: String? = null,
    val pendingInterstitial: Boolean = false,
    val pendingRewardedAd: RewardedAdRequest? = null,
    val studioSyncRevision: Int = 0
) {
    val activeBracket: TournamentBracket?
        get() = vault.brackets.firstOrNull { it.id == selectedBracketId } ?: vault.brackets.firstOrNull()
}

class HubViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = TournamentHubRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(HubUiState())
    val uiState: StateFlow<HubUiState> = _uiState.asStateFlow()

    private var timerTickerJob: Job? = null

    init {
        viewModelScope.launch {
            val loaded = repository.loadVault()
            _uiState.update {
                it.copy(
                    vault = loaded,
                    selectedBracketId = loaded.brackets.firstOrNull()?.id
                )
            }
        }
        startMasterTimerLoop()
    }

    private fun startMasterTimerLoop() {
        timerTickerJob?.cancel()
        timerTickerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                _uiState.update { state ->
                    val sb = state.scoreboard
                    var updated = sb
                    if (sb.footballTimerRunning) {
                        updated = updated.copy(footballElapsedSec = sb.footballElapsedSec + 1)
                    }
                    if (sb.chessActiveSide == 1 && sb.chessClockASec > 0) {
                        val nextA = (sb.chessClockASec - 1).coerceAtLeast(0)
                        updated = updated.copy(
                            chessClockASec = nextA,
                            chessActiveSide = if (nextA == 0) 0 else 1
                        )
                    } else if (sb.chessActiveSide == 2 && sb.chessClockBSec > 0) {
                        val nextB = (sb.chessClockBSec - 1).coerceAtLeast(0)
                        updated = updated.copy(
                            chessClockBSec = nextB,
                            chessActiveSide = if (nextB == 0) 0 else 2
                        )
                    }
                    if (sb.raidTimerRunning) {
                        val nextRaid = (sb.raidTimerSec - 1).coerceAtLeast(0)
                        updated = updated.copy(
                            raidTimerSec = nextRaid,
                            raidTimerRunning = nextRaid > 0
                        )
                    }
                    if (sb.customTimerRunning) {
                        val nextCustom = (sb.customTimerSec - 1).coerceAtLeast(0)
                        updated = updated.copy(
                            customTimerSec = nextCustom,
                            customTimerRunning = nextCustom > 0
                        )
                    }
                    if (updated === sb) state else state.copy(scoreboard = updated)
                }
            }
        }
    }

    private fun persistVault(transform: (HubVaultSnapshot) -> HubVaultSnapshot) {
        val nextVault = transform(_uiState.value.vault)
        _uiState.update { it.copy(vault = nextVault, studioSyncRevision = it.studioSyncRevision + 1) }
        viewModelScope.launch {
            repository.saveVault(nextVault)
        }
    }

    fun clearStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun showNotice(message: String) {
        _uiState.update { it.copy(statusNotice = message) }
    }

    // =========================================================================
    // Arena Scoreboard & Multi-Sport Logic
    // =========================================================================

    fun selectSport(sport: SportType) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val next = sb.copy(
                sport = sport,
                footballTimerRunning = false,
                chessActiveSide = 0,
                raidTimerRunning = false,
                customTimerRunning = false
            )
            state.copy(scoreboard = next, studioSyncRevision = state.studioSyncRevision + 1)
        }
    }

    fun updateMatchMeta(tournamentTitle: String, venue: String, teamA: String, teamB: String) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    tournamentTitle = tournamentTitle.take(64),
                    venue = venue.take(48),
                    teamA = teamA.take(36),
                    teamB = teamB.take(36)
                ),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    fun resetScoreboard() {
        _uiState.update { state ->
            val current = state.scoreboard
            state.copy(
                scoreboard = LiveScoreboardState(
                    sport = current.sport,
                    tournamentTitle = current.tournamentTitle,
                    venue = current.venue,
                    teamA = current.teamA,
                    teamB = current.teamB,
                    maxOvers = current.maxOvers,
                    gullyRulePreset = current.gullyRulePreset,
                    chessPresetLabel = current.chessPresetLabel,
                    chessIncrementSec = current.chessIncrementSec,
                    chessClockASec = if (current.chessPresetLabel.contains("5+")) 300 else if (current.chessPresetLabel.contains("3+")) 180 else 600,
                    chessClockBSec = if (current.chessPresetLabel.contains("5+")) 300 else if (current.chessPresetLabel.contains("3+")) 180 else 600,
                    roomGameName = current.roomGameName,
                    roomId = current.roomId,
                    roomPassword = current.roomPassword,
                    roomMapPreset = current.roomMapPreset,
                    activeCustomGameId = current.activeCustomGameId,
                    customPointStep = current.customPointStep,
                    customTargetScore = current.customTargetScore,
                    customTimerSec = current.customTimerSec
                ),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    // --- Cricket ---
    fun addCricketRun(runs: Int, countBall: Boolean = true) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val maxBalls = if (sb.isSuperOver) 6 else sb.maxOvers * 6
            val nextBalls = if (countBall) (sb.ballsBowled + 1).coerceAtMost(maxBalls) else sb.ballsBowled
            state.copy(
                scoreboard = sb.copy(
                    scoreA = (sb.scoreA + runs).coerceAtLeast(0),
                    ballsBowled = nextBalls
                ),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    fun addCricketWicket() {
        _uiState.update { state ->
            val sb = state.scoreboard
            val maxWickets = if (sb.isSuperOver) 2 else 10
            val maxBalls = if (sb.isSuperOver) 6 else sb.maxOvers * 6
            state.copy(
                scoreboard = sb.copy(
                    wicketsA = (sb.wicketsA + 1).coerceAtMost(maxWickets),
                    ballsBowled = (sb.ballsBowled + 1).coerceAtMost(maxBalls)
                ),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    fun toggleSuperOver() {
        _uiState.update { state ->
            val sb = state.scoreboard
            val nextSuper = !sb.isSuperOver
            state.copy(
                scoreboard = sb.copy(
                    isSuperOver = nextSuper,
                    scoreA = 0,
                    wicketsA = 0,
                    ballsBowled = 0
                ),
                statusNotice = if (nextSuper) "Super Over activated (1 Over · 2 Wickets Max)" else "Returned to standard overs"
            )
        }
    }

    fun setCricketPreset(overs: Int, gullyRule: String) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    maxOvers = overs.coerceIn(1, 50),
                    gullyRulePreset = gullyRule,
                    isSuperOver = false
                )
            )
        }
    }

    fun setTargetScoreB(target: Int) {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(scoreB = target.coerceAtLeast(0)))
        }
    }

    // --- Football ---
    fun toggleFootballTimer() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(footballTimerRunning = !state.scoreboard.footballTimerRunning))
        }
    }

    fun switchFootballHalf(half: Int) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    footballHalf = half,
                    footballElapsedSec = if (half == 2) 45 * 60 else if (half == 3) 90 * 60 else 0,
                    footballTimerRunning = false
                )
            )
        }
    }

    fun addFootballCard(isTeamA: Boolean, isRed: Boolean) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val next = when {
                isTeamA && !isRed -> sb.copy(yellowCardsA = sb.yellowCardsA + 1)
                isTeamA && isRed -> sb.copy(redCardsA = sb.redCardsA + 1)
                !isTeamA && !isRed -> sb.copy(yellowCardsB = sb.yellowCardsB + 1)
                else -> sb.copy(redCardsB = sb.redCardsB + 1)
            }
            state.copy(scoreboard = next)
        }
    }

    fun togglePenaltyShootout() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(penaltyMode = !state.scoreboard.penaltyMode))
        }
    }

    fun addPenaltyGoal(isTeamA: Boolean) {
        _uiState.update { state ->
            val sb = state.scoreboard
            state.copy(
                scoreboard = if (isTeamA) sb.copy(penaltiesA = sb.penaltiesA + 1) else sb.copy(penaltiesB = sb.penaltiesB + 1),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    // --- Chess ---
    fun setChessPreset(label: String, baseSeconds: Int, incrementSec: Int) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    chessPresetLabel = label,
                    chessIncrementSec = incrementSec,
                    chessClockASec = baseSeconds,
                    chessClockBSec = baseSeconds,
                    chessActiveSide = 0
                )
            )
        }
    }

    fun tapChessClock(pressedSide: Int) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val next = when {
                sb.chessActiveSide == 0 -> sb.copy(chessActiveSide = if (pressedSide == 1) 2 else 1)
                sb.chessActiveSide == 1 && pressedSide == 1 -> sb.copy(
                    chessClockASec = sb.chessClockASec + sb.chessIncrementSec,
                    chessActiveSide = 2
                )
                sb.chessActiveSide == 2 && pressedSide == 2 -> sb.copy(
                    chessClockBSec = sb.chessClockBSec + sb.chessIncrementSec,
                    chessActiveSide = 1
                )
                else -> sb
            }
            state.copy(scoreboard = next)
        }
    }

    fun pauseChessClock() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(chessActiveSide = 0))
        }
    }

    fun recordChessResult(result: String) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val next = when (result) {
                "A" -> sb.copy(chessPointsA = sb.chessPointsA + 1.0, chessActiveSide = 0)
                "B" -> sb.copy(chessPointsB = sb.chessPointsB + 1.0, chessActiveSide = 0)
                else -> sb.copy(chessPointsA = sb.chessPointsA + 0.5, chessPointsB = sb.chessPointsB + 0.5, chessActiveSide = 0)
            }
            state.copy(scoreboard = next, studioSyncRevision = state.studioSyncRevision + 1)
        }
    }

    // --- Carrom ---
    fun toggleCarromMode() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(carromDoubles = !state.scoreboard.carromDoubles))
        }
    }

    fun nextCarromBoard() {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    carromBoardNumber = state.scoreboard.carromBoardNumber + 1,
                    carromQueenStatus = "On Board"
                )
            )
        }
    }

    fun updateCarromQueen(status: String, awardBonusToA: Boolean? = null) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val nextA = if (awardBonusToA == true) sb.scoreA + 3 else sb.scoreA
            val nextB = if (awardBonusToA == false) sb.scoreB + 3 else sb.scoreB
            state.copy(
                scoreboard = sb.copy(
                    carromQueenStatus = status,
                    scoreA = nextA,
                    scoreB = nextB
                ),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    // --- Badminton & Table Tennis (with Deuce Logic) ---
    fun addRacketPoint(isTeamA: Boolean) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val target = if (sb.sport == SportType.BADMINTON) 21 else 11
            val cap = if (sb.sport == SportType.BADMINTON) 30 else 99
            var nextA = if (isTeamA) sb.scoreA + 1 else sb.scoreA
            var nextB = if (!isTeamA) sb.scoreB + 1 else sb.scoreB
            var setsA = sb.setsWonA
            var setsB = sb.setsWonB
            var setNum = sb.currentSetNumber
            var notice: String? = null

            val deuce = nextA >= target - 1 && nextB >= target - 1 && kotlin.math.abs(nextA - nextB) < 2
            val aWonSet = (nextA >= target && nextA - nextB >= 2) || nextA >= cap
            val bWonSet = (nextB >= target && nextB - nextA >= 2) || nextB >= cap

            if (aWonSet) {
                setsA++
                setNum++
                nextA = 0
                nextB = 0
                notice = "${sb.teamA} won Set ${setNum - 1}!"
            } else if (bWonSet) {
                setsB++
                setNum++
                nextA = 0
                nextB = 0
                notice = "${sb.teamB} won Set ${setNum - 1}!"
            }

            state.copy(
                scoreboard = sb.copy(
                    scoreA = nextA,
                    scoreB = nextB,
                    setsWonA = setsA,
                    setsWonB = setsB,
                    currentSetNumber = setNum,
                    deuceActive = deuce && !aWonSet && !bWonSet
                ),
                statusNotice = notice ?: state.statusNotice,
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    // --- Kabaddi ---
    fun toggleRaidTimer() {
        _uiState.update { state ->
            val sb = state.scoreboard
            val resetIfZero = if (sb.raidTimerSec <= 0) 30 else sb.raidTimerSec
            state.copy(
                scoreboard = sb.copy(
                    raidTimerSec = resetIfZero,
                    raidTimerRunning = !sb.raidTimerRunning
                )
            )
        }
    }

    fun resetRaidTimer() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(raidTimerSec = 30, raidTimerRunning = false))
        }
    }

    fun recordEmptyRaid(isTeamA: Boolean) {
        _uiState.update { state ->
            val sb = state.scoreboard
            if (isTeamA) {
                val count = (sb.emptyRaidsA + 1) % 3
                val notice = if (count == 2) "${sb.teamA}: Next raid is DO-OR-DIE!" else null
                state.copy(scoreboard = sb.copy(emptyRaidsA = count), statusNotice = notice ?: state.statusNotice)
            } else {
                val count = (sb.emptyRaidsB + 1) % 3
                val notice = if (count == 2) "${sb.teamB}: Next raid is DO-OR-DIE!" else null
                state.copy(scoreboard = sb.copy(emptyRaidsB = count), statusNotice = notice ?: state.statusNotice)
            }
        }
    }

    // --- Generic Score / Esports Room / Custom Game ---
    fun adjustGenericScore(isTeamA: Boolean, delta: Int) {
        _uiState.update { state ->
            val sb = state.scoreboard
            val nextA = if (isTeamA) (sb.scoreA + delta).coerceAtLeast(0) else sb.scoreA
            val nextB = if (!isTeamA) (sb.scoreB + delta).coerceAtLeast(0) else sb.scoreB
            state.copy(
                scoreboard = sb.copy(scoreA = nextA, scoreB = nextB),
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    fun updateEsportsRoom(gameName: String, roomId: String, roomPassword: String, mapPreset: String) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    roomGameName = gameName.take(48),
                    roomId = roomId.take(40),
                    roomPassword = roomPassword.take(40),
                    roomMapPreset = mapPreset.take(64)
                )
            )
        }
    }

    fun saveActiveRoomToVault() {
        val sb = _uiState.value.scoreboard
        if (sb.roomId.isBlank()) {
            showNotice("Enter a Room ID first to save it to your Vault.")
            return
        }
        addOrUpdateNote(
            VaultNote(
                title = "${sb.roomGameName} Room (${sb.roomId})",
                category = NoteCategory.ROOM_VAULT,
                sport = SportType.ESPORTS_1V1,
                content = "Preset: ${sb.roomMapPreset}\nMatch: ${sb.teamA} vs ${sb.teamB}",
                roomId = sb.roomId,
                roomPassword = sb.roomPassword,
                tags = listOf("Custom Room", "1v1")
            )
        )
        showNotice("Room ID & Password saved to Notes Vault!")
    }

    fun applyCustomGameToArena(rule: CustomGameRule) {
        _uiState.update { state ->
            state.copy(
                scoreboard = state.scoreboard.copy(
                    sport = SportType.CUSTOM_GAME,
                    tournamentTitle = rule.name,
                    teamA = rule.teamALabel,
                    teamB = rule.teamBLabel,
                    scoreA = 0,
                    scoreB = 0,
                    activeCustomGameId = rule.id,
                    customPointStep = rule.pointStep,
                    customTargetScore = rule.targetScore,
                    customTimerSec = rule.timerSeconds,
                    customTimerRunning = false
                ),
                statusNotice = "Loaded custom game: ${rule.name}",
                studioSyncRevision = state.studioSyncRevision + 1
            )
        }
    }

    fun toggleCustomTimer() {
        _uiState.update { state ->
            state.copy(scoreboard = state.scoreboard.copy(customTimerRunning = !state.scoreboard.customTimerRunning))
        }
    }

    // =========================================================================
    // Knockout Brackets (4 / 8 / 16 Players)
    // =========================================================================

    fun selectBracket(bracketId: String) {
        _uiState.update { it.copy(selectedBracketId = bracketId, studioSyncRevision = it.studioSyncRevision + 1) }
    }

    fun createBracket(title: String, sport: SportType, size: BracketSize, participantLines: List<String>) {
        if (size.requiresRewardUnlock && !_uiState.value.vault.unlocks.unlocked16PlayerBrackets) {
            requestRewardedAd(
                featureKey = "bracket_16",
                title = "Unlock 16-Player Knockout Brackets",
                description = "Watch a short sponsored reward preview to permanently unlock 16-player tournament brackets."
            )
            return
        }
        val cleaned = participantLines.map { it.trim() }.filter { it.isNotBlank() }
        val padded = (0 until size.count).map { idx ->
            cleaned.getOrNull(idx) ?: "Player ${idx + 1}"
        }
        val bracket = TournamentHubRepository.buildKnockoutBracket(
            title = title.ifBlank { "${sport.displayName} ${size.count}-Player Cup" },
            sport = sport,
            participants = padded
        )
        persistVault { v -> v.copy(brackets = listOf(bracket) + v.brackets) }
        _uiState.update {
            it.copy(
                selectedBracketId = bracket.id,
                statusNotice = "Created ${size.count}-player bracket: ${bracket.title}"
            )
        }
    }

    fun advanceWinner(bracketId: String, matchId: String, winnerName: String) {
        persistVault { v ->
            v.copy(
                brackets = v.brackets.map { b ->
                    if (b.id == bracketId) {
                        TournamentHubRepository.advanceBracketWinner(b, matchId, winnerName)
                    } else {
                        b
                    }
                }
            )
        }
    }

    fun deleteBracket(bracketId: String) {
        persistVault { v -> v.copy(brackets = v.brackets.filterNot { it.id == bracketId }) }
        _uiState.update { state ->
            state.copy(
                selectedBracketId = state.vault.brackets.firstOrNull()?.id,
                statusNotice = "Bracket deleted."
            )
        }
    }

    // =========================================================================
    // Game Logic, Notes Vault & Custom Game Builder
    // =========================================================================

    fun setNoteFilter(category: NoteCategory?) {
        _uiState.update { it.copy(noteFilterCategory = category) }
    }

    fun setNoteSearch(query: String) {
        _uiState.update { it.copy(noteSearchQuery = query) }
    }

    fun addOrUpdateNote(note: VaultNote) {
        persistVault { v ->
            val exists = v.notes.any { it.id == note.id }
            val updated = if (exists) {
                v.notes.map { if (it.id == note.id) note.copy(updatedAtMs = System.currentTimeMillis()) else it }
            } else {
                listOf(note.copy(updatedAtMs = System.currentTimeMillis())) + v.notes
            }
            v.copy(notes = updated)
        }
    }

    fun deleteNote(noteId: String) {
        persistVault { v -> v.copy(notes = v.notes.filterNot { it.id == noteId }) }
        showNotice("Note removed from Vault.")
    }

    fun saveAiTextToVault(title: String, sport: SportType, aiText: String) {
        val clean = aiText.trim()
        if (clean.isBlank()) return
        addOrUpdateNote(
            VaultNote(
                title = title.ifBlank { "AI Strategy · ${sport.displayName}" }.take(100),
                category = NoteCategory.AI_STRATEGY,
                sport = sport,
                content = clean,
                tags = listOf("Raj Dev AI", sport.shortLabel)
            )
        )
        showNotice("Saved AI response to Notes Vault!")
    }

    fun addCustomGame(rule: CustomGameRule) {
        persistVault { v -> v.copy(customGames = listOf(rule) + v.customGames) }
        showNotice("Saved custom game: ${rule.name}")
    }

    fun deleteCustomGame(ruleId: String) {
        persistVault { v -> v.copy(customGames = v.customGames.filterNot { it.id == ruleId }) }
    }

    // =========================================================================
    // JSON Backup Export & Import
    // =========================================================================

    fun buildExportJson(): String = repository.exportToJsonString(_uiState.value.vault)

    fun importBackupJson(rawJson: String) {
        val result = repository.importFromJsonString(rawJson)
        result.onSuccess { imported ->
            _uiState.update {
                it.copy(
                    vault = imported,
                    selectedBracketId = imported.brackets.firstOrNull()?.id,
                    statusNotice = "Imported ${imported.brackets.size} brackets & ${imported.notes.size} notes!",
                    studioSyncRevision = it.studioSyncRevision + 1
                )
            }
            viewModelScope.launch { repository.saveVault(imported) }
        }.onFailure { err ->
            showNotice(err.localizedMessage ?: "Failed to import JSON backup.")
        }
    }

    // =========================================================================
    // Monetization Hooks (AndroidBridge.showInterstitial / showRewardedAd)
    // =========================================================================

    fun triggerInterstitialHook() {
        _uiState.update { it.copy(pendingInterstitial = true) }
    }

    fun dismissInterstitialHook() {
        _uiState.update { it.copy(pendingInterstitial = false) }
    }

    fun requestRewardedAd(featureKey: String, title: String, description: String) {
        _uiState.update {
            it.copy(
                pendingRewardedAd = RewardedAdRequest(
                    featureKey = featureKey,
                    title = title,
                    description = description
                )
            )
        }
    }

    fun completeRewardedAdUnlock() {
        val req = _uiState.value.pendingRewardedAd ?: return
        persistVault { v ->
            val nextUnlocks = when (req.featureKey) {
                "bracket_16" -> v.unlocks.copy(unlocked16PlayerBrackets = true)
                "poster_themes" -> v.unlocks.copy(unlockedProPosterThemes = true)
                "premium_badges" -> v.unlocks.copy(unlockedPremiumBadges = true)
                else -> v.unlocks.copy(
                    unlocked16PlayerBrackets = true,
                    unlockedProPosterThemes = true,
                    unlockedPremiumBadges = true
                )
            }
            v.copy(unlocks = nextUnlocks)
        }
        _uiState.update {
            it.copy(
                pendingRewardedAd = null,
                statusNotice = "Unlocked: ${req.title}!"
            )
        }
    }

    fun cancelRewardedAd() {
        _uiState.update { it.copy(pendingRewardedAd = null) }
    }

    // =========================================================================
    // Bridge Payload for Built-In HTML5 Canvas Match & Poster Studio
    // =========================================================================

    fun buildStudioPayloadJson(): String {
        val state = _uiState.value
        val sb = state.scoreboard
        val bracket = state.activeBracket
        return JSONObject()
            .put("sport", sb.sport.displayName)
            .put("tournamentTitle", sb.tournamentTitle.ifBlank { bracket?.title ?: "Raj Dev Championship" })
            .put("venue", sb.venue)
            .put("teamA", sb.teamA)
            .put("teamB", sb.teamB)
            .put("scoreA", sb.formattedScoreSummaryA())
            .put("scoreB", sb.formattedScoreSummaryB())
            .put("champion", bracket?.champion?.ifBlank { sb.teamA } ?: sb.teamA)
            .put("subtitle", when (sb.sport) {
                SportType.CRICKET -> "RR ${sb.cricketRunRate} · ${sb.gullyRulePreset}"
                SportType.FOOTBALL -> "Half ${sb.footballHalf} · ${sb.footballElapsedSec / 60}'"
                SportType.CHESS -> sb.chessPresetLabel
                SportType.CARROM -> "Board #${sb.carromBoardNumber} · Queen: ${sb.carromQueenStatus}"
                SportType.BADMINTON, SportType.TABLE_TENNIS -> "Set ${sb.currentSetNumber}" + if (sb.deuceActive) " · DEUCE" else ""
                SportType.KABADDI -> "Raid Clock ${sb.raidTimerSec}s"
                SportType.ESPORTS_1V1 -> sb.roomMapPreset
                SportType.CUSTOM_GAME -> "Target ${sb.customTargetScore} pts"
            })
            .put("unlockedProThemes", state.vault.unlocks.unlockedProPosterThemes)
            .put("unlockedPremiumBadges", state.vault.unlocks.unlockedPremiumBadges)
            .toString()
    }
}
