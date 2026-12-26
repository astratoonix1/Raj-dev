package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.rajDevDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "raj_dev_preferences"
)

data class UserStudioPreferences(
    val selectedVoiceId: String = "Zephyr",
    val autoSpeakReplies: Boolean = false,
    val sourceLanguage: String = "Auto Detect",
    val targetLanguage: String = "Hindi",
    val useCustomBackend: Boolean = true,
    val backendUrl: String = VoicePreferencesRepository.DEFAULT_BACKEND_URL,
    val backendAccessKey: String = VoicePreferencesRepository.defaultBackendAccessKey(),
    val backupApiKey: String = "",
    val deviceId: String = ""
) {
    val isRenderBackendActive: Boolean
        get() = useCustomBackend && backendUrl.isNotBlank()
}

class VoicePreferencesRepository(private val context: Context) {

    private object Keys {
        val VOICE_ID = stringPreferencesKey("selected_voice_id")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_replies")
        val SOURCE_LANG = stringPreferencesKey("translate_source_lang")
        val TARGET_LANG = stringPreferencesKey("translate_target_lang")
        val USE_CUSTOM_BACKEND = booleanPreferencesKey("use_custom_backend")
        val BACKEND_URL = stringPreferencesKey("backend_url")
        val BACKEND_ACCESS_KEY = stringPreferencesKey("backend_access_key")
        val BACKUP_API_KEY = stringPreferencesKey("backup_api_key")
        val DEVICE_ID = stringPreferencesKey("device_id")
    }

    val preferencesFlow: Flow<UserStudioPreferences> = context.rajDevDataStore.data.map { prefs ->
        val savedUrl = normalizeBaseUrl(prefs[Keys.BACKEND_URL].orEmpty())
        val isMissingOrLegacy = savedUrl.isBlank() || LEGACY_URLS.any { savedUrl.equals(it, ignoreCase = true) }
        val effectiveUrl = if (isMissingOrLegacy) DEFAULT_BACKEND_URL else savedUrl
        val effectiveUseBackend = if (isMissingOrLegacy) {
            true
        } else {
            prefs[Keys.USE_CUSTOM_BACKEND] ?: true
        }
        val savedKey = prefs[Keys.BACKEND_ACCESS_KEY]?.trim().orEmpty()
        val effectiveKey = savedKey.ifBlank { defaultBackendAccessKey() }
        UserStudioPreferences(
            selectedVoiceId = prefs[Keys.VOICE_ID] ?: "Zephyr",
            autoSpeakReplies = prefs[Keys.AUTO_SPEAK] ?: false,
            sourceLanguage = prefs[Keys.SOURCE_LANG] ?: "Auto Detect",
            targetLanguage = prefs[Keys.TARGET_LANG] ?: "Hindi",
            useCustomBackend = effectiveUseBackend,
            backendUrl = effectiveUrl,
            backendAccessKey = effectiveKey,
            backupApiKey = prefs[Keys.BACKUP_API_KEY]?.trim().orEmpty(),
            deviceId = prefs[Keys.DEVICE_ID] ?: ""
        )
    }

    suspend fun ensureDeviceId(): String {
        val current = context.rajDevDataStore.data.first()[Keys.DEVICE_ID]
        if (!current.isNullOrBlank()) return current
        val created = "rajdev_" + UUID.randomUUID().toString().replace("-", "").take(16)
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.DEVICE_ID] = created
        }
        return created
    }

    suspend fun setSelectedVoice(voiceId: String) {
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.VOICE_ID] = voiceId
        }
    }

    suspend fun setAutoSpeak(enabled: Boolean) {
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.AUTO_SPEAK] = enabled
        }
    }

    suspend fun setTranslationLanguages(source: String, target: String) {
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.SOURCE_LANG] = source
            prefs[Keys.TARGET_LANG] = target
        }
    }

    suspend fun setBackupApiKey(apiKey: String) {
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.BACKUP_API_KEY] = apiKey.trim()
        }
    }

    suspend fun setBackendConfig(
        enabled: Boolean,
        url: String,
        accessKey: String
    ) {
        val normalized = normalizeBaseUrl(url).ifBlank { DEFAULT_BACKEND_URL }
        context.rajDevDataStore.edit { prefs ->
            prefs[Keys.USE_CUSTOM_BACKEND] = enabled && normalized.isNotBlank()
            prefs[Keys.BACKEND_URL] = normalized
            prefs[Keys.BACKEND_ACCESS_KEY] = accessKey.trim()
        }
    }

    /**
     * Wipes local preferences, cached files, and saved local workspace files (mirrors Android Clear Data).
     */
    suspend fun clearAllLocalData() {
        context.rajDevDataStore.edit { it.clear() }
        try {
            context.filesDir.listFiles()?.forEach { file ->
                if (file.name != "datastore") {
                    file.deleteRecursively()
                }
            }
            context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val DEFAULT_BACKEND_URL = "https://solar-sari-dminemraj-b234628b.cloud.mistral.run"
        private val LEGACY_URLS = setOf(
            "https://teacher-ai-studio.onrender.com",
            "https://ai-backend-raj-apk.onrender.com"
        )
        private const val ACCESS_KEY_PLACEHOLDER = "YOUR_RENDER_ACCESS_KEY"

        fun defaultBackendAccessKey(): String {
            val injected = BuildConfig.RENDER_ACCESS_KEY.trim()
            return if (injected.isNotBlank() && injected != ACCESS_KEY_PLACEHOLDER) injected else ""
        }

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                else -> "https://$trimmed"
            }
        }
    }
}
