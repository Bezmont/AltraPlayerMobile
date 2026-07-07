package com.altraplayer.mobile.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }

enum class ArtistViewMode(val label: String) {
    HYBRID("Hybrid (albums & songs)"),
    ALBUMS("Albums only"),
}

enum class SongSort(val label: String) {
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    RECENTLY_ADDED("Recently Added"),
    YEAR("Year"),
    DURATION("Duration"),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = true,
    val ignoreShortTracks: Boolean = true,
    val gridView: Boolean = true,
    val songSort: SongSort = SongSort.TITLE,
    val artistViewMode: ArtistViewMode = ArtistViewMode.HYBRID,
    val resumeOnHeadsetConnect: Boolean = false,
    /** SAF tree uri of the chosen music folder (for display + persisted access). */
    val musicFolderUri: String? = null,
    /** Human-readable folder name shown in Settings. */
    val musicFolderName: String? = null,
    /** MediaStore RELATIVE_PATH prefix, e.g. "Music/MyStuff/" (Android 10+). */
    val musicFolderRelativePath: String? = null,
    /** Absolute path fallback for the legacy DATA filter (pre-Android 10). */
    val musicFolderAbsolutePath: String? = null,
    /** Remote-control WebSocket server (off by default). */
    val remoteEnabled: Boolean = false,
    val remotePort: Int = 5000,
    /** 6-char pairing code a remote must send to authenticate ("" until generated). */
    val remoteToken: String = "",
) {
    val hasMusicFolder: Boolean
        get() = musicFolderRelativePath != null || musicFolderAbsolutePath != null
}

/** Persisted playback state for resume-on-relaunch. */
data class SavedPlayback(
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

private val Context.dataStore by preferencesDataStore(name = "altra_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val DYNAMIC = booleanPreferencesKey("dynamic_color")
        val IGNORE_SHORT = booleanPreferencesKey("ignore_short_tracks")
        val GRID = booleanPreferencesKey("grid_view")
        val SORT = stringPreferencesKey("song_sort")
        val ARTIST_VIEW = stringPreferencesKey("artist_view_mode")
        val RESUME_HEADSET = booleanPreferencesKey("resume_on_headset")
        val FOLDER_URI = stringPreferencesKey("music_folder_uri")
        val FOLDER_NAME = stringPreferencesKey("music_folder_name")
        val FOLDER_REL = stringPreferencesKey("music_folder_rel")
        val FOLDER_ABS = stringPreferencesKey("music_folder_abs")
        val QUEUE_INDEX = intPreferencesKey("queue_index")
        val QUEUE_POSITION = longPreferencesKey("queue_position")
        val QUEUE_SHUFFLE = booleanPreferencesKey("queue_shuffle")
        val QUEUE_REPEAT = intPreferencesKey("queue_repeat")
        val REMOTE_ENABLED = booleanPreferencesKey("remote_enabled")
        val REMOTE_PORT = intPreferencesKey("remote_port")
        val REMOTE_TOKEN = stringPreferencesKey("remote_token")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            themeMode = prefs[Keys.THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            dynamicColor = prefs[Keys.DYNAMIC] ?: true,
            ignoreShortTracks = prefs[Keys.IGNORE_SHORT] ?: true,
            gridView = prefs[Keys.GRID] ?: true,
            songSort = prefs[Keys.SORT]?.let { runCatching { SongSort.valueOf(it) }.getOrNull() }
                ?: SongSort.TITLE,
            artistViewMode = prefs[Keys.ARTIST_VIEW]?.let { runCatching { ArtistViewMode.valueOf(it) }.getOrNull() }
                ?: ArtistViewMode.HYBRID,
            resumeOnHeadsetConnect = prefs[Keys.RESUME_HEADSET] ?: false,
            musicFolderUri = prefs[Keys.FOLDER_URI],
            musicFolderName = prefs[Keys.FOLDER_NAME],
            musicFolderRelativePath = prefs[Keys.FOLDER_REL],
            musicFolderAbsolutePath = prefs[Keys.FOLDER_ABS],
            remoteEnabled = prefs[Keys.REMOTE_ENABLED] ?: false,
            remotePort = prefs[Keys.REMOTE_PORT] ?: 5000,
            remoteToken = prefs[Keys.REMOTE_TOKEN] ?: "",
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) =
        edit { it[Keys.THEME] = mode.name }

    suspend fun setDynamicColor(enabled: Boolean) =
        edit { it[Keys.DYNAMIC] = enabled }

    suspend fun setIgnoreShortTracks(enabled: Boolean) =
        edit { it[Keys.IGNORE_SHORT] = enabled }

    suspend fun setGridView(enabled: Boolean) =
        edit { it[Keys.GRID] = enabled }

    suspend fun setSongSort(sort: SongSort) =
        edit { it[Keys.SORT] = sort.name }

    suspend fun setArtistViewMode(mode: ArtistViewMode) =
        edit { it[Keys.ARTIST_VIEW] = mode.name }

    suspend fun setResumeOnHeadsetConnect(enabled: Boolean) =
        edit { it[Keys.RESUME_HEADSET] = enabled }

    // --- Remote control ---
    /** Enable/disable the remote server; generates a pairing token on first enable. */
    suspend fun setRemoteEnabled(enabled: Boolean) = edit {
        it[Keys.REMOTE_ENABLED] = enabled
        if (enabled && it[Keys.REMOTE_TOKEN].isNullOrEmpty()) {
            it[Keys.REMOTE_TOKEN] = generateToken()
        }
    }

    suspend fun setRemotePort(port: Int) = edit { it[Keys.REMOTE_PORT] = port }

    /** Set the pairing token to a specific value (so it can match a remote). */
    suspend fun setRemoteToken(token: String) = edit { it[Keys.REMOTE_TOKEN] = token }

    /** Rotate the pairing token (invalidates any connected remotes). */
    suspend fun regenerateRemoteToken(): String {
        val token = generateToken()
        edit { it[Keys.REMOTE_TOKEN] = token }
        return token
    }

    private fun generateToken(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = java.security.SecureRandom()
        return buildString { repeat(6) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
    }

    suspend fun setMusicFolder(selection: FolderSelection) = edit {
        it[Keys.FOLDER_URI] = selection.uri
        it[Keys.FOLDER_NAME] = selection.name
        if (selection.relativePath != null) it[Keys.FOLDER_REL] = selection.relativePath
        else it.remove(Keys.FOLDER_REL)
        if (selection.absolutePath != null) it[Keys.FOLDER_ABS] = selection.absolutePath
        else it.remove(Keys.FOLDER_ABS)
    }

    // --- Last playback state (track, position, shuffle, repeat) ---
    // Kept out of the [settings] flow so frequent updates don't churn the UI.
    suspend fun savePlaybackState(
        index: Int,
        positionMs: Long,
        shuffle: Boolean,
        repeatMode: Int,
    ) = edit {
        it[Keys.QUEUE_INDEX] = index
        it[Keys.QUEUE_POSITION] = positionMs
        it[Keys.QUEUE_SHUFFLE] = shuffle
        it[Keys.QUEUE_REPEAT] = repeatMode
    }

    /** The saved playback state, or null if none stored yet. */
    suspend fun loadPlaybackState(): SavedPlayback? {
        val prefs = context.dataStore.data.first()
        val index = prefs[Keys.QUEUE_INDEX] ?: return null
        return SavedPlayback(
            index = index,
            positionMs = prefs[Keys.QUEUE_POSITION] ?: 0L,
            shuffle = prefs[Keys.QUEUE_SHUFFLE] ?: false,
            // 0 == Player.REPEAT_MODE_OFF (kept as a raw Int to avoid a Media3
            // dependency here).
            repeatMode = prefs[Keys.QUEUE_REPEAT] ?: 0,
        )
    }

    suspend fun clearMusicFolder() = edit {
        it.remove(Keys.FOLDER_URI)
        it.remove(Keys.FOLDER_NAME)
        it.remove(Keys.FOLDER_REL)
        it.remove(Keys.FOLDER_ABS)
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit(block)
    }
}
