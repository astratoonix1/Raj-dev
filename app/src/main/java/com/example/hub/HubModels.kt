package com.example.hub

import java.util.UUID

enum class SportType(
    val displayName: String,
    val shortLabel: String,
    val defaultRulesHint: String
) {
    CRICKET(
        displayName = "Cricket",
        shortLabel = "Cricket",
        defaultRulesHint = "6 balls/over, Run Rate auto-calculated, Super Over & Box/Gully custom rules."
    ),
    FOOTBALL(
        displayName = "Football",
        shortLabel = "Football",
        defaultRulesHint = "45 min halves, Yellow/Red card log, and Penalty Shootout tracker."
    ),
    CHESS(
        displayName = "Chess",
        shortLabel = "Chess",
        defaultRulesHint = "Dual chess clock (Rapid 10+0, Blitz 5+0, Bullet 3+2) & Win/Draw/Loss points."
    ),
    CARROM(
        displayName = "Carrom",
        shortLabel = "Carrom",
        defaultRulesHint = "Singles/Doubles board points, 25-point target & Queen (+3) cover tracking."
    ),
    BADMINTON(
        displayName = "Badminton",
        shortLabel = "Badminton",
        defaultRulesHint = "21-point sets, best-of-3, automatic deuce (2-point lead up to 30)."
    ),
    TABLE_TENNIS(
        displayName = "Table Tennis",
        shortLabel = "Table Tennis",
        defaultRulesHint = "11-point sets, best-of-5, automatic deuce (2-point lead) & serve tracker."
    ),
    KABADDI(
        displayName = "Kabaddi",
        shortLabel = "Kabaddi",
        defaultRulesHint = "30-second raid clock, Do-or-Die raid counter, Super Tackle (+2) & All-Out (+2)."
    ),
    ESPORTS_1V1(
        displayName = "Mobile Esports & 1v1",
        shortLabel = "Esports 1v1",
        defaultRulesHint = "1v1/Squad custom room rounds, Room ID/Password copy vault & sensitivity/HUD notes."
    ),
    CUSTOM_GAME(
        displayName = "Custom Game",
        shortLabel = "Custom",
        defaultRulesHint = "Use your own custom scoring rules, point step, win target & match timer."
    )
}

enum class NoteCategory(val label: String) {
    TACTICS("Tactics & Formations"),
    RULES("Game Logic & Rules"),
    SENSITIVITY_HUD("Sensitivity & HUD"),
    ROOM_VAULT("Room ID & Pass"),
    CUSTOM_GAME("Custom Game"),
    AI_STRATEGY("AI Generated")
}

enum class BracketSize(val count: Int, val requiresRewardUnlock: Boolean) {
    FOUR(4, false),
    EIGHT(8, false),
    SIXTEEN(16, true)
}

data class BracketMatch(
    val id: String = UUID.randomUUID().toString(),
    val roundIndex: Int,
    val matchIndex: Int,
    val playerA: String,
    val playerB: String,
    val scoreA: Int = 0,
    val scoreB: Int = 0,
    val winner: String = ""
)

data class TournamentBracket(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val sport: SportType,
    val size: Int,
    val participants: List<String>,
    val matches: List<BracketMatch>,
    val champion: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class VaultNote(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val category: NoteCategory,
    val sport: SportType,
    val content: String,
    val roomId: String = "",
    val roomPassword: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class CustomGameRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val teamALabel: String = "Team A",
    val teamBLabel: String = "Team B",
    val pointStep: Int = 1,
    val targetScore: Int = 15,
    val timerSeconds: Int = 300,
    val rulesDescription: String = ""
)

data class HubUnlocks(
    val unlocked16PlayerBrackets: Boolean = false,
    val unlockedProPosterThemes: Boolean = false,
    val unlockedPremiumBadges: Boolean = false
)

data class HubVaultSnapshot(
    val schemaVersion: Int = 1,
    val brackets: List<TournamentBracket> = emptyList(),
    val notes: List<VaultNote> = emptyList(),
    val customGames: List<CustomGameRule> = emptyList(),
    val unlocks: HubUnlocks = HubUnlocks()
)

data class LiveScoreboardState(
    val sport: SportType = SportType.CRICKET,
    val tournamentTitle: String = "Raj Dev Championship",
    val venue: String = "Lumding Arena",
    val teamA: String = "Team Alpha",
    val teamB: String = "Team Blaze",
    val scoreA: Int = 0,
    val scoreB: Int = 0,

    // Cricket specific
    val wicketsA: Int = 0,
    val ballsBowled: Int = 0,
    val maxOvers: Int = 6,
    val isSuperOver: Boolean = false,
    val gullyRulePreset: String = "Box Cricket (1-Hand 1-Tip Out)",

    // Football specific
    val footballHalf: Int = 1,
    val footballElapsedSec: Int = 0,
    val footballTimerRunning: Boolean = false,
    val yellowCardsA: Int = 0,
    val redCardsA: Int = 0,
    val yellowCardsB: Int = 0,
    val redCardsB: Int = 0,
    val penaltyMode: Boolean = false,
    val penaltiesA: Int = 0,
    val penaltiesB: Int = 0,

    // Chess specific
    val chessPresetLabel: String = "Rapid 10+0",
    val chessIncrementSec: Int = 0,
    val chessClockASec: Int = 600,
    val chessClockBSec: Int = 600,
    val chessActiveSide: Int = 0, // 0 = paused, 1 = White(A), 2 = Black(B)
    val chessPointsA: Double = 0.0,
    val chessPointsB: Double = 0.0,

    // Carrom specific
    val carromDoubles: Boolean = false,
    val carromBoardNumber: Int = 1,
    val carromQueenStatus: String = "On Board", // On Board, Pocketed by A, Covered by A, Pocketed by B, Covered by B

    // Badminton & Table Tennis specific
    val setsWonA: Int = 0,
    val setsWonB: Int = 0,
    val currentSetNumber: Int = 1,
    val deuceActive: Boolean = false,

    // Kabaddi specific
    val raidTimerSec: Int = 30,
    val raidTimerRunning: Boolean = false,
    val emptyRaidsA: Int = 0,
    val emptyRaidsB: Int = 0,

    // Esports 1v1 & Custom Room specific
    val roomGameName: String = "BGMI / Free Fire 1v1",
    val roomId: String = "",
    val roomPassword: String = "",
    val roomMapPreset: String = "TDM Warehouse · Headshot Only",

    // Custom game specific
    val activeCustomGameId: String? = null,
    val customPointStep: Int = 1,
    val customTargetScore: Int = 15,
    val customTimerSec: Int = 300,
    val customTimerRunning: Boolean = false
) {
    val cricketOversFormatted: String
        get() = "${ballsBowled / 6}.${ballsBowled % 6}"

    val cricketRunRate: String
        get() {
            if (ballsBowled <= 0) return "0.00"
            val rate = (scoreA.toDouble() / ballsBowled.toDouble()) * 6.0
            return String.format(java.util.Locale.US, "%.2f", rate)
        }

    fun formattedScoreSummaryA(): String = when (sport) {
        SportType.CRICKET -> "$scoreA/$wicketsA ($cricketOversFormatted ov)"
        SportType.CHESS -> String.format(java.util.Locale.US, "%.1f pts", chessPointsA)
        SportType.BADMINTON, SportType.TABLE_TENNIS -> "$scoreA (Sets: $setsWonA)"
        SportType.FOOTBALL -> if (penaltyMode) "$scoreA (Pen $penaltiesA)" else "$scoreA"
        else -> "$scoreA"
    }

    fun formattedScoreSummaryB(): String = when (sport) {
        SportType.CRICKET -> "$scoreB"
        SportType.CHESS -> String.format(java.util.Locale.US, "%.1f pts", chessPointsB)
        SportType.BADMINTON, SportType.TABLE_TENNIS -> "$scoreB (Sets: $setsWonB)"
        SportType.FOOTBALL -> if (penaltyMode) "$scoreB (Pen $penaltiesB)" else "$scoreB"
        else -> "$scoreB"
    }
}
