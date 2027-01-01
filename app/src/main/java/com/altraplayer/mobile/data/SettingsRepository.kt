package com.altraplayer.mobile.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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
    /** Picking a track in the play queue while shuffling turns shuffle off. */
    val queuePickDisablesShuffle: Boolean = false,
    /** Reordering the play queue while shuffling turns shuffle off. */
    val queueReorderDisablesShuffle: Boolean = false,
    /** Pinch on the Now Playing artwork opens a sticky full-screen zoom. */
    val artworkZoomEnabled: Boolean = true,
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
    /** Equalizer on/off — loaded onto the in-app EQ processor when the service starts. */
    val eqEnabled: Boolean = false,
    /** Per-band levels in millibels, restored directly (never via preset index). */
    val eqBandLevels: List<Int> = emptyList(),
    /** Cosmetic "currently selected preset" hint; "" means Custom. Not restored by index. */
    val eqPresetName: String = "",
    /** The one-time "save phone-only playlists to the library folder" offer was declined. */
    val phonePlaylistExportDismissed: Boolean = false,
    /** Minutes of radio kept for rewinding while a station plays; 0 = no buffer. */
    val radioBufferMinutes: Int = 30,
    /**
     * While charging with the app on screen, minutes to keep the screen on after the last
     * touch: 0 = follow Android's timeout, [KEEP_SCREEN_ALWAYS] = never turn off.
     */
    val keepScreenOnMinutes: Int = 0,
    /** Apply [keepScreenOnMinutes] only while music or radio is playing. */
    val keepScreenOnOnlyPlaying: Boolean = true,
) {
    val hasMusicFolder: Boolean
        get() = musicFolderRelativePath != null || musicFolderAbsolutePath != null
}

/** [AppSettings.keepScreenOnMinutes] value for "always on". */
const val KEEP_SCREEN_ALWAYS = -1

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
        val QUEUE_PICK_UNSHUFFLE = booleanPreferencesKey("queue_pick_disables_shuffle")
        val QUEUE_REORDER_UNSHUFFLE = booleanPreferencesKey("queue_reorder_disables_shuffle")
        val ARTWORK_ZOOM = booleanPreferencesKey("artwork_zoom_enabled")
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
        val RADIO_FAVORITES = stringSetPreferencesKey("radio_favorites")
        val LAST_RADIO_STATION = stringPreferencesKey("last_radio_station")
        val EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val EQ_BAND_LEVELS = stringPreferencesKey("eq_band_levels")
        val EQ_PRESET_NAME = stringPreferencesKey("eq_preset_name")
        val PHONE_PLAYLIST_EXPORT_DISMISSED = booleanPreferencesKey("phone_playlist_export_dismissed")
        val RADIO_BUFFER_MINUTES = intPreferencesKey("radio_buffer_minutes")
        val KEEP_SCREEN_ON_MINUTES = intPreferencesKey("keep_screen_on_minutes")
        val KEEP_SCREEN_ON_ONLY_PLAYING = booleanPreferencesKey("keep_screen_on_only_playing")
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
            queuePickDisablesShuffle = prefs[Keys.QUEUE_PICK_UNSHUFFLE] ?: false,
            queueReorderDisablesShuffle = prefs[Keys.QUEUE_REORDER_UNSHUFFLE] ?: false,
            artworkZoomEnabled = prefs[Keys.ARTWORK_ZOOM] ?: true,
            musicFolderUri = prefs[Keys.FOLDER_URI],
            musicFolderName = prefs[Keys.FOLDER_NAME],
            musicFolderRelativePath = prefs[Keys.FOLDER_REL],
            musicFolderAbsolutePath = prefs[Keys.FOLDER_ABS],
            remoteEnabled = prefs[Keys.REMOTE_ENABLED] ?: false,
            remotePort = prefs[Keys.REMOTE_PORT] ?: 5000,
            remoteToken = prefs[Keys.REMOTE_TOKEN] ?: "",
            eqEnabled = prefs[Keys.EQ_ENABLED] ?: false,
            eqBandLevels = prefs[Keys.EQ_BAND_LEVELS]
                ?.takeIf { it.isNotBlank() }
                ?.split(",")
                ?.mapNotNull { it.toIntOrNull() }
                ?: emptyList(),
            eqPresetName = prefs[Keys.EQ_PRESET_NAME] ?: "",
            phonePlaylistExportDismissed = prefs[Keys.PHONE_PLAYLIST_EXPORT_DISMISSED] ?: false,
            radioBufferMinutes = (prefs[Keys.RADIO_BUFFER_MINUTES] ?: 30).coerceIn(0, 60),
            keepScreenOnMinutes = prefs[Keys.KEEP_SCREEN_ON_MINUTES] ?: 0,
            keepScreenOnOnlyPlaying = prefs[Keys.KEEP_SCREEN_ON_ONLY_PLAYING] ?: true,
        )
    }

    suspend fun setPhonePlaylistExportDismissed() =
        edit { it[Keys.PHONE_PLAYLIST_EXPORT_DISMISSED] = true }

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

    suspend fun setQueuePickDisablesShuffle(enabled: Boolean) =
        edit { it[Keys.QUEUE_PICK_UNSHUFFLE] = enabled }

    suspend fun setQueueReorderDisablesShuffle(enabled: Boolean) =
        edit { it[Keys.QUEUE_REORDER_UNSHUFFLE] = enabled }

    suspend fun setArtworkZoomEnabled(enabled: Boolean) =
        edit { it[Keys.ARTWORK_ZOOM] = enabled }

    suspend fun setRadioBufferMinutes(minutes: Int) =
        edit { it[Keys.RADIO_BUFFER_MINUTES] = minutes }

    suspend fun setKeepScreenOnMinutes(minutes: Int) =
        edit { it[Keys.KEEP_SCREEN_ON_MINUTES] = minutes }

    suspend fun setKeepScreenOnOnlyPlaying(enabled: Boolean) =
        edit { it[Keys.KEEP_SCREEN_ON_ONLY_PLAYING] = enabled }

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

    // --- Radio ---
    // Kept out of [settings] (their own flow) so a star toggle doesn't churn the
    // whole app-settings stream. Favorite ids are "<serviceId>:<stationId>".
    val radioFavorites: Flow<Set<String>> =
        context.dataStore.data.map { it[Keys.RADIO_FAVORITES] ?: emptySet() }

    suspend fun toggleRadioFavorite(id: String) = edit {
        val current = it[Keys.RADIO_FAVORITES] ?: emptySet()
        it[Keys.RADIO_FAVORITES] = if (id in current) current - id else current + id
    }

    /** Remember the last station started, so tapping Radio can resume it. */
    suspend fun setLastRadioStation(serviceId: String, stationId: String) = edit {
        it[Keys.LAST_RADIO_STATION] = "$serviceId:$stationId"
    }

    /** (serviceId, stationId) of the last station played, or null if none. */
    suspend fun loadLastRadioStation(): Pair<String, String>? {
        val raw = context.dataStore.data.first()[Keys.LAST_RADIO_STATION] ?: return null
        val serviceId = raw.substringBefore(':', "")
        val stationId = raw.substringAfter(':', "")
        return if (serviceId.isNotEmpty() && stationId.isNotEmpty()) serviceId to stationId else null
    }

    // --- Equalizer ---
    suspend fun setEqEnabled(enabled: Boolean) = edit { it[Keys.EQ_ENABLED] = enabled }

    suspend fun setEqBandLevels(levels: List<Int>) = edit {
        it[Keys.EQ_BAND_LEVELS] = levels.joinToString(",")
    }

    suspend fun setEqPresetName(name: String) = edit { it[Keys.EQ_PRESET_NAME] = name }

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
