package com.tingshu.reader.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class EngineType { SHERPA, SYSTEM }

data class AppSettings(
    val engine: EngineType,
    /** Catalog id of the selected offline model. */
    val modelId: String,
    /** Speaker id per offline model id. */
    val speakers: Map<String, Int>,
    /** Package name of the system TTS engine, or null for the system default. */
    val systemEnginePackage: String?,
    val speed: Float,
    /** Last sleep timer choice in minutes; [SLEEP_END_OF_CHAPTER] or 0 for off. */
    val sleepTimerMinutes: Int,
    val lastBookId: Long?,
) {
    fun speakerFor(modelId: String, default: Int): Int = speakers[modelId] ?: default

    companion object {
        const val SLEEP_END_OF_CHAPTER = -1
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.0f
    }
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context, private val defaultModelId: String) {

    private object Keys {
        val engine = stringPreferencesKey("engine")
        val modelId = stringPreferencesKey("model_id")
        val systemEngine = stringPreferencesKey("system_engine")
        val speed = floatPreferencesKey("speed")
        val sleepTimer = intPreferencesKey("sleep_timer_minutes")
        val lastBook = longPreferencesKey("last_book_id")
        const val SPEAKER_PREFIX = "speaker_"
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            engine = prefs[Keys.engine]?.let { runCatching { EngineType.valueOf(it) }.getOrNull() }
                ?: EngineType.SHERPA,
            modelId = prefs[Keys.modelId] ?: defaultModelId,
            speakers = prefs.asMap().mapNotNull { (key, value) ->
                if (key.name.startsWith(Keys.SPEAKER_PREFIX) && value is Int) {
                    key.name.removePrefix(Keys.SPEAKER_PREFIX) to value
                } else {
                    null
                }
            }.toMap(),
            systemEnginePackage = prefs[Keys.systemEngine]?.takeIf { it.isNotEmpty() },
            speed = (prefs[Keys.speed] ?: 1.0f).coerceIn(AppSettings.MIN_SPEED, AppSettings.MAX_SPEED),
            sleepTimerMinutes = prefs[Keys.sleepTimer] ?: 30,
            lastBookId = prefs[Keys.lastBook],
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setEngine(engine: EngineType) = context.dataStore.edit { it[Keys.engine] = engine.name }

    suspend fun setModel(modelId: String) = context.dataStore.edit { it[Keys.modelId] = modelId }

    suspend fun setSpeaker(modelId: String, speaker: Int) =
        context.dataStore.edit { it[intPreferencesKey(Keys.SPEAKER_PREFIX + modelId)] = speaker }

    suspend fun setSystemEngine(packageName: String?) =
        context.dataStore.edit { it[Keys.systemEngine] = packageName.orEmpty() }

    suspend fun setSpeed(speed: Float) = context.dataStore.edit {
        it[Keys.speed] = speed.coerceIn(AppSettings.MIN_SPEED, AppSettings.MAX_SPEED)
    }

    suspend fun setSleepTimerMinutes(minutes: Int) = context.dataStore.edit { it[Keys.sleepTimer] = minutes }

    suspend fun setLastBook(bookId: Long?) = context.dataStore.edit {
        if (bookId == null) it.remove(Keys.lastBook) else it[Keys.lastBook] = bookId
    }
}
