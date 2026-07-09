package com.altraplayer.mobile.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import android.net.Uri
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.data.radio.RadioService
import kotlinx.coroutines.launch
import com.altraplayer.mobile.ui.components.MiniPlayer
import com.altraplayer.mobile.ui.components.RadioDisplay
import com.altraplayer.mobile.ui.radio.RadioScreen
import com.altraplayer.mobile.ui.library.AlbumDetailScreen
import com.altraplayer.mobile.ui.library.AlbumsScreen
import com.altraplayer.mobile.ui.library.ArtistDetailScreen
import com.altraplayer.mobile.ui.library.ArtistsScreen
import com.altraplayer.mobile.ui.library.GenreDetailScreen
import com.altraplayer.mobile.ui.library.GenresScreen
import com.altraplayer.mobile.ui.library.PlaylistDetailScreen
import com.altraplayer.mobile.ui.library.PlaylistsScreen
import com.altraplayer.mobile.ui.library.SongsScreen
import com.altraplayer.mobile.ui.nowplaying.NowPlayingScreen
import com.altraplayer.mobile.ui.queue.QueueScreen
import com.altraplayer.mobile.ui.search.SearchScreen
import com.altraplayer.mobile.ui.equalizer.EqualizerScreen
import com.altraplayer.mobile.ui.settings.SettingsScreen

private val audioPermission: String
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

@Composable
fun AltraRoot(library: LibraryViewModel, radio: RadioViewModel) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    val audioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (granted) {
            library.start()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(hasPermission) {
        if (hasPermission) library.start()
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalPlayback provides library.playback) {
        if (hasPermission) {
            MainScaffold(library, radio)
        } else {
            PermissionRequest(onRequest = { audioLauncher.launch(audioPermission) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(library: LibraryViewModel, radio: RadioViewModel) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route

    val topLevel = TopDestination.entries.map { it.route }
    val isTopLevel = route in topLevel
    // Hide the whole bottom bar (mini player + nav) on the immersive Now Playing
    // screen; it's shown on every other screen.
    val showBottomBar = route != Routes.NOW_PLAYING

    val playback = LocalPlayback.current
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val isPlaying by playback.isPlaying.collectAsStateWithLifecycle()
    val positionMs by playback.positionMs.collectAsStateWithLifecycle()
    val durationMs by playback.durationMs.collectAsStateWithLifecycle()
    val songsById by library.songsById.collectAsStateWithLifecycle()
    val currentSong: Song? = currentMediaId?.toLongOrNull()?.let { songsById[it] }

    // Radio state: when a station is streaming, the mini player shows it instead
    // of a library song (they share one player), and reserves the same space.
    val currentRadioStation by playback.currentRadioStation.collectAsStateWithLifecycle()
    val radioTrackTitle by playback.radioTrackTitle.collectAsStateWithLifecycle()
    val radioDisplay: RadioDisplay? = currentRadioStation?.let { station ->
        RadioDisplay(
            title = station.title,
            subtitle = radioTrackTitle?.takeIf { it.isNotBlank() }
                ?: RadioService.fromId(station.serviceId).displayName,
            artworkUri = station.imageUrl?.let { Uri.parse(it) },
        )
    }
    // Whether the bottom overlay currently has content to reserve room for.
    val hasNowPlaying = currentSong != null || radioDisplay != null

    // Size of the preserved local music queue — drives the drawer's Local Queue
    // entry, which is shown only when there's a queue to return to.
    val localQueueCount by playback.localQueueCount.collectAsStateWithLifecycle()

    // Jump to Now Playing whenever the user initiates fresh playback anywhere —
    // but not while browsing the queue, where the user is deliberately choosing
    // tracks and expects to stay put.
    LaunchedEffect(Unit) {
        playback.openNowPlaying.collect {
            val current = navController.currentBackStackEntry?.destination?.route
            if (current != Routes.NOW_PLAYING && current != Routes.QUEUE) {
                navController.navigate(Routes.NOW_PLAYING) { launchSingleTop = true }
            }
        }
    }

    // Pop back to the last top-level browser (skipping Now Playing / Queue / detail).
    val returnToBrowser: () -> Unit = {
        val topRoutes = TopDestination.entries.map { it.route }.toSet()
        while (navController.currentBackStackEntry?.destination?.route !in topRoutes) {
            if (!navController.popBackStack()) break
        }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Shared top-bar actions for the browser chrome.
    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val openSearch: () -> Unit = { navController.navigate(Routes.SEARCH) }
    val openSettings: () -> Unit = { navController.navigate(Routes.SETTINGS) }

    // Return to the preserved music queue (restoring it from radio if needed) and
    // open the Queue screen. Wired to the drawer's Local ▸ Queue entry. Re-root the
    // back stack on the local library first, so Back from the queue leaves through
    // the local stack rather than returning to the Radio browser (which would then
    // auto-resume the station).
    val openLocalQueue: () -> Unit = {
        scope.launch { drawerState.close() }
        if (currentRadioStation != null) playback.returnToLocalQueue()
        navController.navigate(Routes.ARTISTS) {
            popUpTo(navController.graph.id) { inclusive = true }
            launchSingleTop = true
        }
        navController.navigate(Routes.QUEUE) { launchSingleTop = true }
    }

    val navigateTop: (String) -> Unit = { dest ->
        scope.launch { drawerState.close() }
        navController.navigate(dest) {
            // Keep a single browser at the base of the back stack: switching
            // browsers replaces the current one, so Back from a browser exits
            // rather than cycling through previously-visited browsers. (The
            // drawer is only reachable from a top-level browser, so `route` is
            // always the current browser here.)
            route?.let { current -> popUpTo(current) { inclusive = true } }
            launchSingleTop = true
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = isTopLevel || drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    "Altra Player",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(24.dp),
                )
                HorizontalDivider()

                DrawerSectionLabel("Local")
                TopDestination.entries.filter { !it.streaming }.forEach { dest ->
                    NavigationDrawerItem(
                        label = { Text(dest.label) },
                        icon = { Icon(dest.icon, contentDescription = null) },
                        selected = route == dest.route,
                        onClick = { navigateTop(dest.route) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
                // Only offer the queue when there's something in it to return to.
                if (localQueueCount > 0) {
                    NavigationDrawerItem(
                        label = { Text("Queue") },
                        icon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null) },
                        selected = route == Routes.QUEUE,
                        onClick = openLocalQueue,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }

                DrawerSectionLabel("Streaming")
                TopDestination.entries.filter { it.streaming }.forEach { dest ->
                    NavigationDrawerItem(
                        label = { Text(dest.label) },
                        icon = { Icon(dest.icon, contentDescription = null) },
                        selected = route == dest.route,
                        onClick = { navigateTop(dest.route) },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        },
    ) {
    // The mini player is an overlay (not a Scaffold bottomBar) so the content
    // area never resizes as you navigate. Otherwise entering/leaving Now Playing
    // — the only screen that hides it — would resize the content and reflow the
    // outgoing screen mid-transition. Each browser likewise hosts its own
    // TopAppBar (BrowserChrome) so the top never toggles either. Screens reserve
    // room for the overlay through [screenInsets].
    Scaffold(contentWindowInsets = WindowInsets(0)) { _ ->
        Box(Modifier.fillMaxSize()) {
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            // Regular screens sit below the status bar and clear the mini player
            // (when a track is loaded). Now Playing is immersive: only system-bar
            // insets, no mini-player reservation (it hides the overlay).
            val screenInsets = Modifier.padding(
                top = topInset,
                bottom = if (hasNowPlaying) MiniPlayerBarHeight + navInset else navInset,
            )
            val nowPlayingInsets = Modifier.padding(top = topInset, bottom = navInset)
            // A landscape two-pane browser (Artists) fills the full height and
            // reserves the mini-player space per-pane itself, so it uses only the
            // system-bar insets — no mini-player reservation across both columns.
            val twoPaneInsets = if (landscape) nowPlayingInsets else screenInsets

            NavHost(
                navController = navController,
                startDestination = Routes.ARTISTS,
                modifier = Modifier.fillMaxSize(),
            ) {
                composable(Routes.SONGS) {
                    BrowserChrome(TopDestination.SONGS.label, openDrawer, openSearch, openSettings, screenInsets) { m ->
                        SongsScreen(library, modifier = m)
                    }
                }
                composable(Routes.ALBUMS) {
                    BrowserChrome(TopDestination.ALBUMS.label, openDrawer, openSearch, openSettings, screenInsets) { m ->
                        AlbumsScreen(library, onOpenAlbum = { navController.navigate(Routes.album(it)) }, modifier = m)
                    }
                }
                composable(Routes.ARTISTS) {
                    BrowserChrome(TopDestination.ARTISTS.label, openDrawer, openSearch, openSettings, twoPaneInsets) { m ->
                        ArtistsScreen(
                            library,
                            onOpenArtist = { navController.navigate(Routes.artist(it)) },
                            modifier = m,
                        )
                    }
                }
                composable(Routes.GENRES) {
                    BrowserChrome(TopDestination.GENRES.label, openDrawer, openSearch, openSettings, screenInsets) { m ->
                        GenresScreen(library, onOpenGenre = { navController.navigate(Routes.genre(it)) }, modifier = m)
                    }
                }
                composable(Routes.PLAYLISTS) {
                    BrowserChrome(TopDestination.PLAYLISTS.label, openDrawer, openSearch, openSettings, screenInsets) { m ->
                        PlaylistsScreen(
                            library,
                            onOpenSmart = { navController.navigate(Routes.smartPlaylist(it)) },
                            onOpenUser = { navController.navigate(Routes.userPlaylist(it)) },
                            modifier = m,
                        )
                    }
                }

                composable(Routes.RADIO) {
                    BrowserChrome(TopDestination.RADIO.label, openDrawer, openSearch, openSettings, screenInsets) { m ->
                        RadioScreen(
                            radio,
                            onOpenStation = { navController.navigate(Routes.NOW_PLAYING) { launchSingleTop = true } },
                            modifier = m,
                        )
                    }
                }

                composable(
                    Routes.ALBUM_DETAIL,
                    arguments = listOf(navArgument("albumId") { type = NavType.LongType }),
                ) { entry ->
                    Box(screenInsets) {
                        AlbumDetailScreen(
                            albumId = entry.arguments?.getLong("albumId") ?: 0L,
                            library = library,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
                composable(
                    Routes.ARTIST_DETAIL,
                    arguments = listOf(navArgument("artistId") { type = NavType.LongType }),
                ) { entry ->
                    Box(screenInsets) {
                        ArtistDetailScreen(
                            artistId = entry.arguments?.getLong("artistId") ?: 0L,
                            library = library,
                            onBack = { navController.popBackStack() },
                            onOpenAlbum = { navController.navigate(Routes.album(it)) },
                        )
                    }
                }
                composable(
                    Routes.GENRE_DETAIL,
                    arguments = listOf(navArgument("genreId") { type = NavType.LongType }),
                ) { entry ->
                    Box(screenInsets) {
                        GenreDetailScreen(
                            genreId = entry.arguments?.getLong("genreId") ?: 0L,
                            library = library,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
                composable(
                    Routes.PLAYLIST_DETAIL,
                    arguments = listOf(navArgument("key") { type = NavType.StringType }),
                ) { entry ->
                    Box(screenInsets) {
                        PlaylistDetailScreen(
                            key = entry.arguments?.getString("key") ?: "",
                            library = library,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }

                composable(Routes.NOW_PLAYING) {
                    Box(nowPlayingInsets) {
                        NowPlayingScreen(
                            library = library,
                            radio = radio,
                            onCollapse = { navController.popBackStack() },
                            onOpenQueue = { navController.navigate(Routes.QUEUE) { launchSingleTop = true } },
                            onOpenEqualizer = { navController.navigate(Routes.EQUALIZER) },
                            // Keep Now Playing on the back stack so Back returns to it.
                            onGoToAlbum = { albumId -> navController.navigate(Routes.album(albumId)) },
                            onGoToArtist = { artistId -> navController.navigate(Routes.artist(artistId)) },
                        )
                    }
                }
                composable(Routes.QUEUE) {
                    // Landscape splits into artwork | list; use full-height insets
                    // and let the queue reserve the mini-player space on its list.
                    Box(twoPaneInsets) {
                        QueueScreen(
                            library,
                            onBack = { navController.popBackStack() },
                            onQueueCleared = returnToBrowser,
                            // Keep the queue on the back stack so Back returns to it
                            // (with its scroll position restored).
                            onGoToAlbum = { albumId -> navController.navigate(Routes.album(albumId)) },
                            onGoToArtist = { artistId -> navController.navigate(Routes.artist(artistId)) },
                        )
                    }
                }
                composable(Routes.SEARCH) {
                    Box(screenInsets) {
                        SearchScreen(
                            library,
                            onBack = { navController.popBackStack() },
                            onOpenAlbum = { navController.navigate(Routes.album(it)) },
                            onOpenArtist = { navController.navigate(Routes.artist(it)) },
                        )
                    }
                }
                composable(Routes.SETTINGS) {
                    Box(screenInsets) {
                        SettingsScreen(
                            library,
                            onBack = { navController.popBackStack() },
                            onOpenEqualizer = { navController.navigate(Routes.EQUALIZER) },
                        )
                    }
                }
                composable(Routes.EQUALIZER) {
                    Box(screenInsets) {
                        EqualizerScreen(library, onBack = { navController.popBackStack() })
                    }
                }
            }

            // Mini player overlay — sits above the content's reserved space; never
            // part of the scaffold layout, so toggling it never resizes screens.
            // In landscape two-pane screens it's confined to the relevant column:
            // the queue's right pane, the artist browser's left pane.
            if (showBottomBar) {
                // In landscape two-pane screens the mini player lives in the
                // right column (queue list / artist detail).
                val twoPaneRoute = route == Routes.QUEUE || route == Routes.ARTISTS
                val miniAlign = if (landscape && twoPaneRoute) Alignment.BottomEnd else Alignment.BottomCenter
                val miniWidth = if (landscape && twoPaneRoute) 0.5f else 1f
                Box(Modifier.align(miniAlign).fillMaxWidth(miniWidth)) {
                    MiniPlayer(
                        song = currentSong,
                        radio = radioDisplay,
                        isPlaying = isPlaying,
                        progress = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                        onClick = {
                            // Now Playing handles both music and radio — from the
                            // queue, replace it (rather than stacking another Now
                            // Playing) so toggling the two never grows the stack.
                            navController.navigate(Routes.NOW_PLAYING) {
                                if (route == Routes.QUEUE) popUpTo(Routes.QUEUE) { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        onTogglePlayPause = { playback.togglePlayPause() },
                        onNext = { playback.next() },
                        onOpenQueue = {
                            if (route == Routes.QUEUE) {
                                navController.navigate(Routes.NOW_PLAYING) {
                                    popUpTo(Routes.QUEUE) { inclusive = true }
                                    launchSingleTop = true
                                }
                            } else {
                                navController.navigate(Routes.QUEUE) { launchSingleTop = true }
                            }
                        },
                    )
                }
            }
        }
    }
    }
}

/** Approximate height of the [MiniPlayer] content (excluding the nav-bar inset). */
internal val MiniPlayerBarHeight = 72.dp

/**
 * Chrome for a top-level browser: its own [TopAppBar] (hamburger + search +
 * settings) hosted inside the browser's own scaffold. Because every browser
 * carries its own bar, the outer scaffold never toggles one, so navigating
 * to/from a browser doesn't reflow the outgoing screen. Insets are zeroed
 * (the outer scaffold already accounts for the status bar).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserChrome(
    title: String,
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onOpenDrawer) {
                        Icon(Icons.Filled.Menu, contentDescription = "Menu")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Filled.Search, contentDescription = "Search")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
    ) { padding ->
        content(Modifier.padding(padding))
    }
}

/** Small caps-y label separating the drawer's Local and Streaming groups. */
@Composable
private fun DrawerSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun PermissionRequest(onRequest: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                "Altra Player needs access to your audio files to build your music library.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Button(onClick = onRequest, modifier = Modifier.padding(top = 16.dp)) {
                Text("Grant access")
            }
        }
    }
}
