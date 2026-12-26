package com.example.hub

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private const val TAG = "TournamentHubRepo"
private const val VAULT_FILE_NAME = "rajdev_games_hub_vault.json"
private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024 // 2 MB guard

class TournamentHubRepository(private val context: Context) {

    private val vaultFile: File
        get() = File(context.filesDir, VAULT_FILE_NAME)

    suspend fun loadVault(): HubVaultSnapshot = withContext(Dispatchers.IO) {
        try {
            if (!vaultFile.exists()) {
                val seeded = createStarterVault()
                saveVault(seeded)
                return@withContext seeded
            }
            val raw = vaultFile.readText(Charsets.UTF_8)
            parseSnapshot(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read vault; loading defaults", e)
            createStarterVault()
        }
    }

    suspend fun saveVault(snapshot: HubVaultSnapshot) = withContext(Dispatchers.IO) {
        try {
            val json = serializeSnapshot(snapshot).toString(2)
            val tmpFile = File(context.filesDir, "$VAULT_FILE_NAME.tmp")
            tmpFile.writeText(json, Charsets.UTF_8)
            if (!tmpFile.renameTo(vaultFile)) {
                vaultFile.writeText(json, Charsets.UTF_8)
                tmpFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save hub vault", e)
        }
    }

    fun exportToJsonString(snapshot: HubVaultSnapshot): String {
        return serializeSnapshot(snapshot).toString(2)
    }

    fun importFromJsonString(rawJson: String): Result<HubVaultSnapshot> {
        return try {
            if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
                return Result.failure(IllegalArgumentException("Import file exceeds 2 MB safety limit."))
            }
            val parsed = parseSnapshot(rawJson)
            Result.success(parsed)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Invalid JSON backup file: ${e.localizedMessage}"))
        }
    }

    private fun createStarterVault(): HubVaultSnapshot {
        val sampleBracket = buildKnockoutBracket(
            title = "Weekend Box Cricket Cup",
            sport = SportType.CRICKET,
            participants = listOf("Lumding Strikers", "Assam Titans", "Skyline XI", "Raj Dev Warriors")
        )
        val starterNotes = listOf(
            VaultNote(
                title = "Box & Gully Cricket Official Rules",
                category = NoteCategory.RULES,
                sport = SportType.CRICKET,
                content = "• 6 overs per side, max 2 overs per bowler.\n• 1-tip 1-hand catch out inside box.\n• Straight boundary = 6 runs, side nets = 1 or 2 runs.\n• Tie resolved by 1-over Super Over (2 wickets max).",
                tags = listOf("Box Cricket", "Super Over", "Gully Rules")
            ),
            VaultNote(
                title = "1v1 TDM Room Preset & Sensitivity",
                category = NoteCategory.SENSITIVITY_HUD,
                sport = SportType.ESPORTS_1V1,
                content = "• Mode: TDM Warehouse 1v1 (M416 / Desert Eagle).\n• Camera TPP: 118% | ADS Red Dot: 58% | Gyro Always On: 320%.\n• 4-Finger Claw HUD: Top-left fire, top-right peek+scope.",
                roomId = "4829104",
                roomPassword = "777",
                tags = listOf("1v1", "4-Finger HUD", "Gyro")
            ),
            VaultNote(
                title = "Carrom Queen Cover & Foul Quick Logic",
                category = NoteCategory.TACTICS,
                sport = SportType.CARROM,
                content = "• Queen (+3 pts) MUST be covered by pocketing your own coin on the same or immediate next shot.\n• If uncovered, Queen returns to center circle.\n• First player/team to 25 points (or best of 8 boards) wins.",
                tags = listOf("Carrom", "Queen Rule")
            )
        )
        val starterCustomGames = listOf(
            CustomGameRule(
                name = "Gully Pitthu / Seven Stones",
                teamALabel = "Seekers",
                teamBLabel = "Hitters",
                pointStep = 1,
                targetScore = 5,
                timerSeconds = 180,
                rulesDescription = "Stack all 7 stones before getting tagged to score +1 point. First to 5 points wins."
            )
        )
        return HubVaultSnapshot(
            brackets = listOf(sampleBracket),
            notes = starterNotes,
            customGames = starterCustomGames,
            unlocks = HubUnlocks()
        )
    }

    private fun serializeSnapshot(snapshot: HubVaultSnapshot): JSONObject {
        val root = JSONObject()
        root.put("schemaVersion", snapshot.schemaVersion)

        val bracketsArr = JSONArray()
        snapshot.brackets.forEach { b ->
            val bObj = JSONObject()
            bObj.put("id", b.id)
            bObj.put("title", b.title)
            bObj.put("sport", b.sport.name)
            bObj.put("size", b.size)
            bObj.put("champion", b.champion)
            bObj.put("createdAtMs", b.createdAtMs)
            val pArr = JSONArray()
            b.participants.forEach { pArr.put(it) }
            bObj.put("participants", pArr)
            val mArr = JSONArray()
            b.matches.forEach { m ->
                mArr.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("roundIndex", m.roundIndex)
                        .put("matchIndex", m.matchIndex)
                        .put("playerA", m.playerA)
                        .put("playerB", m.playerB)
                        .put("scoreA", m.scoreA)
                        .put("scoreB", m.scoreB)
                        .put("winner", m.winner)
                )
            }
            bObj.put("matches", mArr)
            bracketsArr.put(bObj)
        }
        root.put("brackets", bracketsArr)

        val notesArr = JSONArray()
        snapshot.notes.forEach { n ->
            val tagsArr = JSONArray()
            n.tags.forEach { tagsArr.put(it) }
            notesArr.put(
                JSONObject()
                    .put("id", n.id)
                    .put("title", n.title)
                    .put("category", n.category.name)
                    .put("sport", n.sport.name)
                    .put("content", n.content)
                    .put("roomId", n.roomId)
                    .put("roomPassword", n.roomPassword)
                    .put("tags", tagsArr)
                    .put("updatedAtMs", n.updatedAtMs)
            )
        }
        root.put("notes", notesArr)

        val customArr = JSONArray()
        snapshot.customGames.forEach { g ->
            customArr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("teamALabel", g.teamALabel)
                    .put("teamBLabel", g.teamBLabel)
                    .put("pointStep", g.pointStep)
                    .put("targetScore", g.targetScore)
                    .put("timerSeconds", g.timerSeconds)
                    .put("rulesDescription", g.rulesDescription)
            )
        }
        root.put("customGames", customArr)

        val unlocksObj = JSONObject()
            .put("unlocked16PlayerBrackets", snapshot.unlocks.unlocked16PlayerBrackets)
            .put("unlockedProPosterThemes", snapshot.unlocks.unlockedProPosterThemes)
            .put("unlockedPremiumBadges", snapshot.unlocks.unlockedPremiumBadges)
        root.put("unlocks", unlocksObj)

        return root
    }

    private fun parseSnapshot(raw: String): HubVaultSnapshot {
        val root = JSONObject(raw)
        val brackets = mutableListOf<TournamentBracket>()
        val bArr = root.optJSONArray("brackets") ?: JSONArray()
        for (i in 0 until bArr.length()) {
            val obj = bArr.optJSONObject(i) ?: continue
            val sport = runCatching { SportType.valueOf(obj.optString("sport", SportType.CRICKET.name)) }
                .getOrDefault(SportType.CRICKET)
            val pList = mutableListOf<String>()
            val pArr = obj.optJSONArray("participants") ?: JSONArray()
            for (p in 0 until pArr.length()) pList.add(pArr.optString(p))

            val mList = mutableListOf<BracketMatch>()
            val mArr = obj.optJSONArray("matches") ?: JSONArray()
            for (m in 0 until mArr.length()) {
                val mo = mArr.optJSONObject(m) ?: continue
                mList.add(
                    BracketMatch(
                        id = mo.optString("id").ifBlank { UUID.randomUUID().toString() },
                        roundIndex = mo.optInt("roundIndex", 0),
                        matchIndex = mo.optInt("matchIndex", 0),
                        playerA = mo.optString("playerA", "TBD"),
                        playerB = mo.optString("playerB", "TBD"),
                        scoreA = mo.optInt("scoreA", 0),
                        scoreB = mo.optInt("scoreB", 0),
                        winner = mo.optString("winner", "")
                    )
                )
            }
            brackets.add(
                TournamentBracket(
                    id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                    title = obj.optString("title", "Tournament").take(80),
                    sport = sport,
                    size = obj.optInt("size", 4).coerceIn(4, 16),
                    participants = pList,
                    matches = mList,
                    champion = obj.optString("champion", ""),
                    createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                )
            )
        }

        val notes = mutableListOf<VaultNote>()
        val nArr = root.optJSONArray("notes") ?: JSONArray()
        for (i in 0 until nArr.length()) {
            val obj = nArr.optJSONObject(i) ?: continue
            val cat = runCatching { NoteCategory.valueOf(obj.optString("category", NoteCategory.RULES.name)) }
                .getOrDefault(NoteCategory.RULES)
            val sport = runCatching { SportType.valueOf(obj.optString("sport", SportType.CRICKET.name)) }
                .getOrDefault(SportType.CRICKET)
            val tags = mutableListOf<String>()
            val tArr = obj.optJSONArray("tags") ?: JSONArray()
            for (t in 0 until tArr.length()) {
                val tag = tArr.optString(t).trim()
                if (tag.isNotBlank()) tags.add(tag)
            }
            notes.add(
                VaultNote(
                    id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                    title = obj.optString("title", "Untitled Note").take(120),
                    category = cat,
                    sport = sport,
                    content = obj.optString("content", "").take(12_000),
                    roomId = obj.optString("roomId", "").take(64),
                    roomPassword = obj.optString("roomPassword", "").take(64),
                    tags = tags,
                    updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis())
                )
            )
        }

        val customGames = mutableListOf<CustomGameRule>()
        val gArr = root.optJSONArray("customGames") ?: JSONArray()
        for (i in 0 until gArr.length()) {
            val obj = gArr.optJSONObject(i) ?: continue
            customGames.add(
                CustomGameRule(
                    id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = obj.optString("name", "Custom Game").take(80),
                    teamALabel = obj.optString("teamALabel", "Team A").take(40),
                    teamBLabel = obj.optString("teamBLabel", "Team B").take(40),
                    pointStep = obj.optInt("pointStep", 1).coerceIn(1, 100),
                    targetScore = obj.optInt("targetScore", 15).coerceIn(1, 999),
                    timerSeconds = obj.optInt("timerSeconds", 300).coerceIn(10, 7200),
                    rulesDescription = obj.optString("rulesDescription", "").take(4000)
                )
            )
        }

        val unlocksObj = root.optJSONObject("unlocks")
        val unlocks = if (unlocksObj != null) {
            HubUnlocks(
                unlocked16PlayerBrackets = unlocksObj.optBoolean("unlocked16PlayerBrackets", false),
                unlockedProPosterThemes = unlocksObj.optBoolean("unlockedProPosterThemes", false),
                unlockedPremiumBadges = unlocksObj.optBoolean("unlockedPremiumBadges", false)
            )
        } else {
            HubUnlocks()
        }

        return HubVaultSnapshot(
            schemaVersion = root.optInt("schemaVersion", 1),
            brackets = brackets,
            notes = notes,
            customGames = customGames,
            unlocks = unlocks
        )
    }

    companion object {
        fun buildKnockoutBracket(
            title: String,
            sport: SportType,
            participants: List<String>
        ): TournamentBracket {
            val normalizedSize = when {
                participants.size <= 4 -> 4
                participants.size <= 8 -> 8
                else -> 16
            }
            val padded = (0 until normalizedSize).map { idx ->
                participants.getOrNull(idx)?.trim()?.takeIf { it.isNotBlank() } ?: "Player ${idx + 1}"
            }
            val matches = mutableListOf<BracketMatch>()
            var roundMatches = normalizedSize / 2
            var roundIdx = 0
            while (roundMatches >= 1) {
                for (m in 0 until roundMatches) {
                    val pA = if (roundIdx == 0) padded[m * 2] else "TBD"
                    val pB = if (roundIdx == 0) padded[m * 2 + 1] else "TBD"
                    matches.add(
                        BracketMatch(
                            roundIndex = roundIdx,
                            matchIndex = m,
                            playerA = pA,
                            playerB = pB
                        )
                    )
                }
                roundMatches /= 2
                roundIdx++
            }
            return TournamentBracket(
                title = title.ifBlank { "${sport.displayName} Knockout" },
                sport = sport,
                size = normalizedSize,
                participants = padded,
                matches = matches
            )
        }

        fun advanceBracketWinner(
            bracket: TournamentBracket,
            matchId: String,
            winnerName: String
        ): TournamentBracket {
            if (winnerName.isBlank() || winnerName == "TBD") return bracket
            val updated = bracket.matches.toMutableList()
            val idx = updated.indexOfFirst { it.id == matchId }
            if (idx < 0) return bracket
            val current = updated[idx]
            updated[idx] = current.copy(winner = winnerName)

            val maxRound = updated.maxOfOrNull { it.roundIndex } ?: 0
            if (current.roundIndex == maxRound) {
                return bracket.copy(matches = updated, champion = winnerName)
            }

            val nextRound = current.roundIndex + 1
            val nextMatchIndex = current.matchIndex / 2
            val isSlotA = (current.matchIndex % 2 == 0)
            val nextIdx = updated.indexOfFirst {
                it.roundIndex == nextRound && it.matchIndex == nextMatchIndex
            }
            if (nextIdx >= 0) {
                val nextMatch = updated[nextIdx]
                updated[nextIdx] = if (isSlotA) {
                    nextMatch.copy(playerA = winnerName, winner = if (nextMatch.winner == nextMatch.playerA) "" else nextMatch.winner)
                } else {
                    nextMatch.copy(playerB = winnerName, winner = if (nextMatch.winner == nextMatch.playerB) "" else nextMatch.winner)
                }
            }
            return bracket.copy(matches = updated)
        }
    }
}
