package eu.pestit.answers.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "answers_settings")

enum class MultiUserMode(val label: String) {
    AUTO("Auto (/info)"),
    MULTI_USER("Multi-user (/vX/uY)"),
    SINGLE_USER("Single-user (/vX)")
}

data class AppSettings(
    val baseUrl: String = DEFAULT_BASE_URL,
    val groupNumber: Int = 1,
    val userNumber: Int = 1,
    val multiUserMode: MultiUserMode = MultiUserMode.AUTO,
    val playbackSpeed: Float = DEFAULT_PLAYBACK_SPEED,
    val autoSpeakNewAnswers: Boolean = true,
    val headphonesOnly: Boolean = true,
    val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    val pollingEnabled: Boolean = true,
    val ttsLanguageTag: String = ""
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://answers.pestit.eu"
        const val DEFAULT_PLAYBACK_SPEED = 0.6f
        const val MIN_PLAYBACK_SPEED = 0.4f
        const val MAX_PLAYBACK_SPEED = 1.5f
        const val DEFAULT_POLL_INTERVAL_MS = 2000L
    }
}

interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun updateBaseUrl(url: String)
    suspend fun updateGroupNumber(group: Int)
    suspend fun updateUserNumber(user: Int)
    suspend fun updateMultiUserMode(mode: MultiUserMode)
    suspend fun updatePlaybackSpeed(speed: Float)
    suspend fun updateAutoSpeak(enabled: Boolean)
    suspend fun updateHeadphonesOnly(enabled: Boolean)
    suspend fun updatePollIntervalMs(intervalMs: Long)
    suspend fun updatePollingEnabled(enabled: Boolean)
    suspend fun updateTtsLanguageTag(tag: String)
}

class SettingsRepository(private val context: Context) : SettingsStore {

    private object Keys {
        val BASE_URL = stringPreferencesKey("base_url")
        val GROUP_NUMBER = intPreferencesKey("group_number")
        val USER_NUMBER = intPreferencesKey("user_number")
        val MULTI_USER_MODE = stringPreferencesKey("multi_user_mode")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak")
        val HEADPHONES_ONLY = booleanPreferencesKey("headphones_only")
        val POLL_INTERVAL_MS = longPreferencesKey("poll_interval_ms")
        val POLLING_ENABLED = booleanPreferencesKey("polling_enabled")
        val TTS_LANGUAGE_TAG = stringPreferencesKey("tts_language_tag")
    }

    override val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val modeName = prefs[Keys.MULTI_USER_MODE] ?: MultiUserMode.AUTO.name
        val mode = runCatching { MultiUserMode.valueOf(modeName) }.getOrDefault(MultiUserMode.AUTO)
        AppSettings(
            baseUrl = prefs[Keys.BASE_URL] ?: AppSettings.DEFAULT_BASE_URL,
            groupNumber = (prefs[Keys.GROUP_NUMBER] ?: 1).coerceAtLeast(1),
            userNumber = (prefs[Keys.USER_NUMBER] ?: 1).coerceAtLeast(1),
            multiUserMode = mode,
            playbackSpeed = (prefs[Keys.PLAYBACK_SPEED] ?: AppSettings.DEFAULT_PLAYBACK_SPEED)
                .coerceIn(AppSettings.MIN_PLAYBACK_SPEED, AppSettings.MAX_PLAYBACK_SPEED),
            autoSpeakNewAnswers = prefs[Keys.AUTO_SPEAK] ?: true,
            headphonesOnly = prefs[Keys.HEADPHONES_ONLY] ?: true,
            pollIntervalMs = (prefs[Keys.POLL_INTERVAL_MS] ?: AppSettings.DEFAULT_POLL_INTERVAL_MS)
                .coerceIn(500L, 30_000L),
            pollingEnabled = prefs[Keys.POLLING_ENABLED] ?: true,
            ttsLanguageTag = prefs[Keys.TTS_LANGUAGE_TAG] ?: ""
        )
    }

    override suspend fun updateBaseUrl(url: String) {
        context.dataStore.edit { it[Keys.BASE_URL] = url.trim().ifEmpty { AppSettings.DEFAULT_BASE_URL } }
    }

    override suspend fun updateGroupNumber(group: Int) {
        context.dataStore.edit { it[Keys.GROUP_NUMBER] = group.coerceAtLeast(1) }
    }

    override suspend fun updateUserNumber(user: Int) {
        context.dataStore.edit { it[Keys.USER_NUMBER] = user.coerceAtLeast(1) }
    }

    override suspend fun updateMultiUserMode(mode: MultiUserMode) {
        context.dataStore.edit { it[Keys.MULTI_USER_MODE] = mode.name }
    }

    override suspend fun updatePlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(AppSettings.MIN_PLAYBACK_SPEED, AppSettings.MAX_PLAYBACK_SPEED)
        context.dataStore.edit { it[Keys.PLAYBACK_SPEED] = clamped }
    }

    override suspend fun updateAutoSpeak(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    override suspend fun updateHeadphonesOnly(enabled: Boolean) {
        context.dataStore.edit { it[Keys.HEADPHONES_ONLY] = enabled }
    }

    override suspend fun updatePollIntervalMs(intervalMs: Long) {
        context.dataStore.edit { it[Keys.POLL_INTERVAL_MS] = intervalMs.coerceIn(500L, 30_000L) }
    }

    override suspend fun updatePollingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.POLLING_ENABLED] = enabled }
    }

    override suspend fun updateTtsLanguageTag(tag: String) {
        context.dataStore.edit { it[Keys.TTS_LANGUAGE_TAG] = tag.trim() }
    }
}
