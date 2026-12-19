package com.example.moodplayer.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

enum class VoiceMode { PUSH_TO_TALK, WAKE_WORD }

/** Which `MediaRecorder.AudioSource` the recognizer reads from. */
enum class MicSource { VOICE_RECOGNITION, VOICE_COMMUNICATION, UNPROCESSED, MIC }

/** Order of the song list (and of the queue built from it). */
enum class LibrarySort { TITLE, DATE_ADDED }

data class Settings(
    val shuffle: Boolean = false,
    /** Media3 `Player.REPEAT_MODE_*` value. */
    val repeatMode: Int = 0,
    val lastMediaId: String? = null,
    val voiceMode: VoiceMode = VoiceMode.PUSH_TO_TALK,
    /** Minimum average Vosk word confidence (0..1) to accept a command. */
    val minConfidence: Float = DEFAULT_MIN_CONFIDENCE,
    val micSource: MicSource = MicSource.VOICE_RECOGNITION,
    val echoCanceler: Boolean = true,
    /** Software echo canceller using the music being played as reference. */
    val musicEchoCanceller: Boolean = true,
    val librarySort: LibrarySort = LibrarySort.TITLE,
) {
    companion object {
        const val DEFAULT_MIN_CONFIDENCE = 0.6f
    }
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val shuffle = booleanPreferencesKey("shuffle")
        val repeat = intPreferencesKey("repeat_mode")
        val lastMediaId = stringPreferencesKey("last_media_id")
        val voiceMode = stringPreferencesKey("voice_mode")
        val minConfidence = floatPreferencesKey("min_confidence")
        val micSource = stringPreferencesKey("mic_source")
        val echoCanceler = booleanPreferencesKey("echo_canceler")
        val musicAec = booleanPreferencesKey("music_aec")
        val librarySort = stringPreferencesKey("library_sort")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): Settings = settings.first()

    private fun Preferences.toSettings() = Settings(
        shuffle = this[Keys.shuffle] ?: false,
        repeatMode = this[Keys.repeat] ?: 0,
        lastMediaId = this[Keys.lastMediaId],
        voiceMode = this[Keys.voiceMode]?.let { runCatching { VoiceMode.valueOf(it) }.getOrNull() }
            ?: VoiceMode.PUSH_TO_TALK,
        minConfidence = this[Keys.minConfidence] ?: Settings.DEFAULT_MIN_CONFIDENCE,
        micSource = this[Keys.micSource]?.let { runCatching { MicSource.valueOf(it) }.getOrNull() }
            ?: MicSource.VOICE_RECOGNITION,
        echoCanceler = this[Keys.echoCanceler] ?: true,
        musicEchoCanceller = this[Keys.musicAec] ?: true,
        librarySort = this[Keys.librarySort]?.let { runCatching { LibrarySort.valueOf(it) }.getOrNull() }
            ?: LibrarySort.TITLE,
    )

    suspend fun setShuffle(v: Boolean) = context.dataStore.edit { it[Keys.shuffle] = v }
    suspend fun setRepeatMode(v: Int) = context.dataStore.edit { it[Keys.repeat] = v }
    suspend fun setLastMediaId(v: String) = context.dataStore.edit { it[Keys.lastMediaId] = v }
    suspend fun setVoiceMode(v: VoiceMode) = context.dataStore.edit { it[Keys.voiceMode] = v.name }
    suspend fun setMinConfidence(v: Float) = context.dataStore.edit { it[Keys.minConfidence] = v }
    suspend fun setMicSource(v: MicSource) = context.dataStore.edit { it[Keys.micSource] = v.name }
    suspend fun setEchoCanceler(v: Boolean) = context.dataStore.edit { it[Keys.echoCanceler] = v }
    suspend fun setMusicEchoCanceller(v: Boolean) = context.dataStore.edit { it[Keys.musicAec] = v }
    suspend fun setLibrarySort(v: LibrarySort) = context.dataStore.edit { it[Keys.librarySort] = v.name }
}
