# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

AltraPlayerMobile ("Altra Player") is a native Android **local music player** (Kotlin + Jetpack Compose, Material 3), modeled loosely on PlayerPro. It plays on-device audio (FLAC/MP3/WAV/etc.) with gapless playback via Media3/ExoPlayer, and browses the library by Artists / Albums / Songs / Genres / Playlists. It also streams internet radio (SomaFM's channel directory, plus single-station KEXP and Classical KING FM) through the same player.

## Build & run

**The terminal `java` on the dev machine is JDK 1.8 — too old for AGP.** Build with Android Studio's bundled JBR (JDK 21):

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew :app:assembleDebug --no-daemon
```

- Normal workflow is to build/run from **Android Studio** (it uses its own JBR automatically). Open the project root and Run.
- **Gotcha:** piping gradle to `tail`/`grep` reports the *pipe's* exit code (0), masking `BUILD FAILED`. Redirect to a file and check `$?` plus `grep -E "BUILD (SUCCESSFUL|FAILED)"`.
- `local.properties` (git-ignored) points `sdk.dir` at the Android SDK.
- No test suite exists yet; there is no lint gate configured. Verify your work by compiling (`assembleDebug`) and confirming `BUILD SUCCESSFUL`.
- **Do not run the app on a device/emulator** (installing the APK, launching it, driving the UI, taking screenshots). Run-testing is expensive and the user does it themselves — stop after a clean build and hand off for the user to run.
- Toolchain is pinned in `gradle/libs.versions.toml` (version catalog): Gradle 8.13, AGP 8.13.2, Kotlin 2.0.21, KSP 2.0.21-1.0.28, Compose BOM 2024.10.01, Media3 1.4.1, Room 2.6.1, Coil 2.7.0, Nav-Compose 2.8.4. minSdk 24, compile/target 35.

All third-party libraries are **Apache-2.0** (Coil, `sh.calvin.reorderable`, AndroidX Room/Palette/Navigation/DataStore) — the project requires redistribution-safe licensing, so keep new dependencies permissively licensed.

## Architecture

Single-module app (`:app`), package root `com.altraplayer.mobile`. Manual DI, no Hilt/Dagger.

### Dependency wiring
- `AltraApp` (Application) owns an `AppContainer` (service locator) created once at startup, exposing four singletons: `MusicRepository`, `SettingsRepository`, `PlaybackConnection`, `RadioRepository`. Reach it anywhere via the `Context.appContainer` extension.
- ViewModels are plain `AndroidViewModel`s that pull collaborators from `appContainer` — so default `viewModel()` construction works without a factory.

### Data layer (`data/`)
- **`MediaStoreScanner`** reads the on-device library via `MediaStore.Audio`, and derives Albums/Artists/Genres from the song rows (no separate music DB). The scan is **scoped to a single user-chosen folder**: it filters by `RELATIVE_PATH` (Android 10+) or the legacy `DATA` column, and returns an empty `LibrarySnapshot` when no folder is set.
- **`FolderPicker`** turns a SAF `OPEN_DOCUMENT_TREE` uri into a `FolderSelection` (display name + relative/absolute path) and persists read permission.
- **Room DB (`data/db/`, `AltraDatabase`)** holds *user* data only: favorites, play counts (powers Recently/Most Played), user playlists + membership, and the persisted play queue. Codegen via **KSP** — Room entity/DAO changes require a rebuild.
- **`MusicRepository`** is the single facade over scanner + DB (scan, favorites, play-count increment, playlist CRUD, queue save/load).
- **`SettingsRepository`** (DataStore Preferences) stores theme mode, dynamic color, the chosen music folder, sort/view prefs, `artistViewMode`, etc.
- **`Sorting.kt`** holds two identity/ordering helpers used app-wide, keep them consistent:
  - `String.sortKey()` — drops a leading "The " for sort/index (so "The Beatles" files under B) but keeps "A"/"An".
  - `String.nameKey()` — normalized artist/album identity (trim + collapse whitespace + lowercase). **Artists are grouped by `nameKey`, not MediaStore `ARTIST_ID`**, because MediaStore assigns duplicate IDs to the same artist. An artist's synthetic id is `name.nameKey().hashCode().toLong()`; anything navigating to or filtering by an artist must use this, not `Song.artistId`.

### Radio (`data/radio/`)
Internet radio streaming, kept decoupled from the on-device library (no Room state, no `MusicRepository` involvement).
- **`RadioService`** enum is the provider list: `SOMA_FM` (full station directory), `KEXP` and `CLASSICAL_KING` (each a single fixed always-on stream). Each entry also carries `supportsHistory` (true for SomaFM/KEXP, false for Classical KING, which has no now-playing API) — gates whether Now Playing shows a history button for that station. Adding a provider means a new enum entry + client + the `when` branches in `RadioRepository`; the UI's service dropdown and station list need no changes.
- **`RadioStation`** carries either a `playlistUrl` (a provider `.pls` to resolve, e.g. SomaFM) or an already-resolved `streamUrl` (single-stream providers like KEXP/Classical KING, which skip resolution entirely). `imageUrl` is either a real provider URL (SomaFM) or a local `android.resource://` URI pointing at a bundled drawable (KEXP/Classical KING have no artwork API — see `res/drawable/kexp_artwork.png` / `king_fm_artwork.png`).
- **`SomaFmClient`** hits `somafm.com/channels.json` for the directory and `api.somafm.com/songs/<id>.json` for history, and resolves each channel's `.pls` playlist to a direct stream URL (ExoPlayer can't parse `.pls` itself). **`KexpClient`** returns one fixed AAC stream and pulls history from KEXP's public plays API (`api.kexp.org/v2/plays`). **`ClassicalKingClient`** returns one fixed AAC stream with no history (KING FM has no public now-playing API). All network clients fail soft — errors are logged and return empty/null so the UI shows a retry state instead of crashing.
- **`RadioRepository`** is the facade (`stations`, `resolveStream`, `history`), caching the station list per service in memory for the process lifetime.
- **`RadioViewModel`** (`ui/RadioViewModel.kt`) backs the Radio browser: loads the selected provider's directory, resolves + starts streams via `PlaybackConnection.playRadio`, tracks favorites (`SettingsRepository.radioFavorites`), and remembers/resumes the last-played station across launches.
- UI lives in `ui/radio/RadioScreen.kt` — provider dropdown + station list. **Portrait** is one column and tapping a station opens **`ui/nowplaying/NowPlayingScreen`**; **landscape** is two-pane (list left, the streaming station's artwork/title/live-track right, above the mini player, which `MainScaffold` confines to that column — `Routes.RADIO` is in its `twoPaneRoute` set), so a tap there just switches stations and the mini player is the way into full-screen Now Playing. There is still no separate radio now-playing *screen*: NowPlayingScreen is radio-aware (see below), keeping one now-playing UI for both music and radio. **Playback mode and UI context are kept in step by `AltraRoot`'s `rootAt(dest)`** (navigate + `popUpTo(graph){inclusive}`): the mini player's radio/local-queue switch buttons re-root on `Routes.RADIO` / `Routes.ARTISTS`, and `leaveNowPlaying` (the back arrow *and* a destination-level `BackHandler` on `NOW_PLAYING`) lands in the browser matching what's playing, popping only when the entry below already matches so scroll position survives. Without this, switching mode in landscape would change the mini player while both panes still showed the other mode. The radio switch navigates rather than calling `enterRadioMode()` unless already on `Routes.RADIO` — `RadioScreen`'s `resumeLastStation()` is the single owner of resuming, so the two can't race to start the same stream.

### Equalizer (`playback/EqualizerController`, `playback/EqAudioProcessor`)
**In-app DSP, not the platform `android.media.audiofx.Equalizer`.** The platform effect was dropped after a One UI 8 update: its vendor (NXP bundle) implementation silenced the A2DP stream to AirPods the instant it was enabled, while speaker/USB/car were fine. `dumpsys media.audio_flinger` showed the HAL signal stopping within 50 ms of the effect taking volume control, with the track still active, so no app-side fix existed. Don't reintroduce the platform effect.
- `EqAudioProcessor` is a Media3 `BaseAudioProcessor` installed in `DefaultAudioSink` through a `DefaultRenderersFactory.buildAudioSink` override in `PlaybackService`. It runs five RBJ biquads (low shelf 60 Hz, peaking 230/910/3600 Hz, high shelf 14 kHz, ±15 dB) on 16-bit or float PCM, passes other encodings through, and bypasses itself when disabled or flat. Parameters cross from the main thread to the playback thread as one immutable `@Volatile` snapshot.
- `EqualizerController` owns the processor (created before the player is built), loads saved settings on start, and holds the fixed band layout plus the stock AOSP preset curves ("Normal" forced truly flat). It is the same on every device and output, with no audio-session attach.
- Exposed to the UI through `PlaybackConnection.equalizerUiState` via a same-process companion-object `StateFlow` singleton on `PlaybackService`, **not** a `MediaSession` custom command — this relies on `PlaybackService` having no `android:process` in the manifest (same process as the UI). Revisit if that ever changes.
- Band levels are persisted raw (millibels) in `AppSettings`/DataStore as the restore source of truth; the selected preset **name** is kept only as a cosmetic "currently selected" hint and is never used to restore.
- UI: `ui/equalizer/EqualizerScreen.kt` (enable toggle, presets, custom vertical drag-bar bands — modeled on `ui/components/DraggableScrollbar`'s gesture pattern since Compose Material3 has no built-in vertical slider), reachable from both Settings and a toggle+edit button on the Now Playing top bar.

### Lyrics (`data/lyrics/LyricsReader`)
Plain (unsynchronised) lyrics embedded in the audio file's own tags — no network lookup, no new dependency.
- Reads through **Media3's `MetadataRetriever`**, so the existing extractors do the container/tag parsing: ID3v2 in MP3, Vorbis comments in FLAC/Ogg. `LyricsReader` only picks lyric-bearing entries out of `Format.metadata`: ID3 **`USLT`** (Media3 has no frame class for it, so it arrives as a raw `BinaryFrame` whose payload — encoding byte, language, null-terminated descriptor, text — is decoded here), `VorbisComment` keys `LYRICS`/`UNSYNCEDLYRICS`, and `TXXX` frames with those descriptions. Synced lyrics (`SYLT`, LRC) are deliberately not handled.
- Results are memoised per song id **including "no lyrics" (cached null)**, because Now Playing asks on every track change to decide whether to enable its lyrics button. Failures are logged and reported as "no lyrics" rather than thrown.
- `ui/lyrics/LyricsScreen.kt` holds the `rememberLyrics(song)` composable (the enable check), the shared `LyricsMenuItem` context-menu entry, and the full-screen view. `Routes.LYRICS` (`lyrics?songId={songId}`) shows one song; the sentinel `Routes.LYRICS_FOLLOW_PLAYBACK` instead tracks whatever is playing, which is how Now Playing opens it so a gapless advance carries the lyrics along.
- Two ways in: the Now Playing lyrics button, and a **Lyrics** entry in every song row's context menu (`SongList`'s overflow menu — also opened by long-pressing the row — and the queue's long-press menu). Both are enabled only once lyrics have been found. Because a `DropdownMenu` composes its content on open, the per-row check reads the file only when the user opens the menu, never while scrolling.
- Menu entries navigate through the **`LocalOpenLyrics`** CompositionLocal (provided in `AltraRoot` next to `LocalPlayback`), since `SongList` sits under every browser/detail/search screen and threading a callback through all of them for one entry isn't worth it. Providing it is why the nav controller is created in `AltraRoot` and passed into `MainScaffold`.

### Playback (`playback/PlaybackConnection`)
The **single source of truth for playback state**, for both the local queue and radio. Holds one `MediaController` bound to `PlaybackService` (a Media3 `MediaSessionService` hosting ExoPlayer). Exposes StateFlows (isPlaying, current media id/index, position, shuffle, repeat, `queueMediaIds`) and the command surface (`playSongs`, `shufflePlay`, `playNext`, `addToQueue`, seek, reorder/remove queue, etc.). It also:
- increments play counts on media-item transitions,
- restores the saved queue on launch (`restoreQueueIfEmpty`, deferred until the controller connects if the scan finishes first). `isRestored` flips true (once, never back) only after that restore has settled; Now Playing and the Queue screen show a spinner until then, so a cold start never renders an empty player/queue. **Saving** the queue (Room) and resume point (DataStore) is *not* done here but in `PlaybackService.persistListener` on the real ExoPlayer — the controller only exists once the UI has opened, so saving from it missed playback that Bluetooth cold-started via `onPlaybackResumption`,
- emits `openNowPlaying` whenever fresh playback starts (`playSongs`/`shufflePlay`) — the UI observes this to auto-navigate to Now Playing. Enqueue-only actions deliberately do **not** emit.
- **`playRadio(station, streamUrl)`** swaps the player onto a radio stream, snapshotting the current local queue (contents/index/position/shuffle/repeat) so `returnToLocalQueue()` can restore it exactly; switching radio → radio does not reset the snapshot. `currentRadioStation` and `radioTrackTitle` expose radio-specific now-playing state. The live ICY title is read on the **real ExoPlayer in `PlaybackService`** (`icyMetadataListener` → the same-process `PlaybackService.icyTitle` singleton, like `equalizerController`) and mirrored into `radioTrackTitle`: `Player.Listener.onMetadata` is one of the callbacks a `MediaController` never receives, so listening for it on the connection only ever saw the first title. `hasRadioStationToResume` says whether `enterRadioMode()` has a last-played station to go back to — it gates the music↔radio switch buttons on Now Playing and the mini player.

### Remote control server (`remote/RemoteControlServer.kt`)
A Java-WebSocket server exposing playback to remote clients, speaking the **exact JSON protocol of the desktop AltraPlayer** (`Services/Remote/`), so the same Android/Wear remotes work against either app. Keep the two in step — a protocol change here needs the same change there.

- **Subscriptions.** A client names its push channels on the auth frame: `{"type":"auth","token":"...","subscribe":["status","art"]}`. An **absent** `subscribe` means everything (so pre-subscription clients are unchanged); an explicitly empty array means nothing. `{"type":"subscribe","channels":[...]}` changes the set mid-session. An explicit `{"type":"queue"}` pull is **always** answered, subscription or not.
- **A moving index sends `queueindex`, never the queue.** `PlaybackService.remoteBroadcastListener` routes `EVENT_TIMELINE_CHANGED` (a real mutation of the item list) to `broadcastQueue()` and `EVENT_MEDIA_ITEM_TRANSITION` (index only) to `broadcastQueueIndex()`. Re-sending every item to convey one integer on each track change was the largest source of remote traffic.
- **Never build a snapshot nobody wants.** Each broadcast checks `anySubscriber(channel)` before marshalling to the main thread, so a status-only client (the watch) costs nothing in queue JSON.
- **Threading:** Java-WebSocket calls back on its own worker threads; the `Player` may only be touched on its application thread, so every read/write goes through `postMain`. `conn.send()` queues internally and does not block. Album-art IO does not touch the player and runs inline on the socket thread.

### UI layer (`ui/`)
Compose + Navigation-Compose, all hosted by **`AltraRoot` → `MainScaffold`**:
- A **`ModalNavigationDrawer`** (hamburger, top-left) is the primary navigation for the five library browsers plus Radio. There is **no bottom navigation bar**; the bottom slot holds only the `MiniPlayer` (hidden on the Now Playing route).
- One `NavHost`, `startDestination = Routes.ARTISTS`. Route strings + arg helpers live in `Destinations.kt` (`Routes`, `TopDestination`). Playlist detail is keyed by a string: `user:<id>` or `smart:<key>` (`SmartPlaylist`).
- **`LibraryViewModel`** is hoisted once (in `MainActivity`) and passed to every screen. It owns the in-memory `LibrarySnapshot` and merges it with Room flows into derived StateFlows (sorted songs, albums, artists, genres, favorites, most/recently played, playlists). The scan is **settings-driven**: an `init` collector rescans whenever permission is granted and the folder/scan settings change. Also exposes the `shuffleAll*` builders (each defines a specific queue order, then calls `shufflePlay`) and all settings mutators.
- Screen groups: `ui/library/` (BrowserScreens = the 5 top-level lists; DetailScreens = album/artist/genre/playlist), `ui/nowplaying/`, `ui/queue/`, `ui/search/`, `ui/settings/`. Reusable pieces in `ui/components/` (`SongList` with per-row context menus, `MiniPlayer`, `Artwork` (Coil), `Cards`, `Dialogs`, and the two fast-scrollers).

### UI conventions worth knowing
- **`PlaybackConnection` is provided via `LocalPlayback`** (CompositionLocal), set in `AltraRoot`. Screens read it with `LocalPlayback.current`.
- **`SongList`** is the workhorse for any song list — tap-to-play (replaces queue), overflow menu (play next / add to queue / add to playlist / favorite / lyrics) reachable from the trailing button *or* a long-press on the row, optional A–Z fast-scroll rail.
- **Two distinct fast-scrollers** in `ui/components/`: `AlphabetScrollbar` (A–Z rail, for alphabetically-sorted browsers) and `DraggableScrollbar` (proportional thumb, for the play queue which has no alphabetical order).
- **Nested-Scaffold inset rule:** detail/queue/search/settings screens are their own `Scaffold` inside `MainScaffold`'s scaffold. To avoid double status/navigation-bar insets, they set **both** `Scaffold(contentWindowInsets = WindowInsets(0))` **and** `TopAppBar(windowInsets = WindowInsets(0))`. Replicate this on any new full-screen route with its own top bar, or you'll get blank strips above/below.
- **Album-art theming:** the Now Playing backdrop extracts a dominant color with Palette (`ui/nowplaying/DominantColor.kt`).
- **`NowPlayingScreen` is radio-aware**: `song` is naturally `null` while a radio station streams (a radio media id doesn't parse as a library song id), and `currentRadioStation`/`radioTrackTitle` from `PlaybackConnection` drive an `isRadio` branch throughout — station artwork/title in place of the pager, no seek bar (live stream, no duration), transport collapses to play/pause only (no prev/next/shuffle/repeat/favorite/queue), and a "Play History" toggle (only for `RadioService.supportsHistory` providers) swaps the artwork slot for a scrolling `RadioTrack` list instead of pushing new layout.

## Current scope / not yet implemented

Deliberately deferred: ID3 metadata editing, delete-from-device, synced/timed lyrics (embedded plain lyrics have shipped — see Architecture), Bass Boost/Stereo Widening/Reverb/Preamp/Limiter/DSP plugins (the band Equalizer itself has shipped — see Architecture), custom skins, "download missing artwork". Album de-duplication is not applied (only artists are name-merged). Folder scoping targets **primary shared storage**; SD-card volumes are best-effort. Launcher icon is a generated adaptive icon placeholder.
