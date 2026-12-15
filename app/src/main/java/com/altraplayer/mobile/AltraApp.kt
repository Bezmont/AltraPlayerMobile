package com.altraplayer.mobile

import android.app.Application
import android.content.Context
import com.altraplayer.mobile.data.MusicRepository
import com.altraplayer.mobile.data.SettingsRepository
import com.altraplayer.mobile.data.playlist.LibraryPlaylistStore
import com.altraplayer.mobile.data.radio.RadioRepository
import com.altraplayer.mobile.playback.PlaybackConnection

/**
 * Application entry point. Owns a simple [AppContainer] service locator so
 * repositories and the playback connection are created once and shared by all
 * ViewModels and screens.
 */
class AltraApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Manual dependency container — small enough that a DI framework is overkill. */
class AppContainer(context: Context) {
    val musicRepository = MusicRepository(context)
    val libraryPlaylists = LibraryPlaylistStore(context)
    val settingsRepository = SettingsRepository(context)
    val radioRepository = RadioRepository()
    val playbackConnection = PlaybackConnection(context, musicRepository, settingsRepository, radioRepository)
}

/** Convenience accessor from any [Context]. */
val Context.appContainer: AppContainer
    get() = (applicationContext as AltraApp).container
