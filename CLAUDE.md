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
- UI lives in `ui/radio/RadioScreen.kt` — provider dropdown + station list only, single-column in both orientations. There is no separate radio now-playing screen: tapping a station (or the mini player, while radio streams) always opens **`ui/nowplaying/NowPlayingScreen`**, which is radio-aware (see below) — this keeps one now-playing UI for both music and radio instead of two parallel ones.

### Equalizer (`playback/EqualizerController`)
Platform `android.media.audiofx.Equalizer` — no new Gradle dependency, part of the Android SDK since API 9.
- `EqualizerController` wraps one `Equalizer` instance and lives inside `PlaybackService`, attached/reattached to the live `ExoPlayer`'s audio session via `AnalyticsListener.onAudioSessionIdChanged` (the session id isn't reliably available synchronously after player construction, and can change later, e.g. on a renderer reset — this single callback covers both cases).
- Exposed to the UI through `PlaybackConnection.equalizerUiState` via a same-process companion-object `StateFlow` singleton on `PlaybackService`, **not** a `MediaSession` custom command — this relies on `PlaybackService` having no `android:process` in the manifest (same process as the UI). Revisit if that ever changes.
- Band levels are persisted raw (millibels) in `AppSettings`/DataStore as the restore source of truth; the selected preset **name** (not index — device/vendor preset indices aren't portable across devices or reinstalls) is kept only as a cosmetic "currently selected" hint and is never used to restore via `usePreset(index)`.
- UI: `ui/equalizer/EqualizerScreen.kt` (enable toggle, presets, custom vertical drag-bar bands — modeled on `ui/components/DraggableScrollbar`'s gesture pattern since Compose Material3 has no built-in vertical slider), reachable from both Settings and a toggle+edit button on the Now Playing top bar.

### Playback (`playback/PlaybackConnection`)
The **single source of truth for playback state**, for both the local queue and radio. Holds one `MediaController` bound to `PlaybackService` (a Media3 `MediaSessionService` hosting ExoPlayer). Exposes StateFlows (isPlaying, current media id/index, position, shuffle, repeat, `queueMediaIds`) and the command surface (`playSongs`, `shufflePlay`, `playNext`, `addToQueue`, seek, reorder/remove queue, etc.). It also:
- increments play counts on media-item transitions,
- persists the queue to Room and restores it on launch (`restoreQueueIfEmpty`),
- emits `openNowPlaying` whenever fresh playback starts (`playSongs`/`shufflePlay`) — the UI observes this to auto-navigate to Now Playing. Enqueue-only actions deliberately do **not** emit.
- **`playRadio(station, streamUrl)`** swaps the player onto a radio stream, snapshotting the current local queue (contents/index/position/shuffle/repeat) so `returnToLocalQueue()` can restore it exactly; switching radio → radio does not reset the snapshot. `currentRadioStation` and `radioTrackTitle` (parsed from ICY metadata) expose radio-specific now-playing state.

### UI layer (`ui/`)
Compose + Navigation-Compose, all hosted by **`AltraRoot` → `MainScaffold`**:
- A **`ModalNavigationDrawer`** (hamburger, top-left) is the primary navigation for the five library browsers plus Radio. There is **no bottom navigation bar**; the bottom slot holds only the `MiniPlayer` (hidden on the Now Playing route).
- One `NavHost`, `startDestination = Routes.ARTISTS`. Route strings + arg helpers live in `Destinations.kt` (`Routes`, `TopDestination`). Playlist detail is keyed by a string: `user:<id>` or `smart:<key>` (`SmartPlaylist`).
- **`LibraryViewModel`** is hoisted once (in `MainActivity`) and passed to every screen. It owns the in-memory `LibrarySnapshot` and merges it with Room flows into derived StateFlows (sorted songs, albums, artists, genres, favorites, most/recently played, playlists). The scan is **settings-driven**: an `init` collector rescans whenever permission is granted and the folder/scan settings change. Also exposes the `shuffleAll*` builders (each defines a specific queue order, then calls `shufflePlay`) and all settings mutators.
- Screen groups: `ui/library/` (BrowserScreens = the 5 top-level lists; DetailScreens = album/artist/genre/playlist), `ui/nowplaying/`, `ui/queue/`, `ui/search/`, `ui/settings/`. Reusable pieces in `ui/components/` (`SongList` with per-row context menus, `MiniPlayer`, `Artwork` (Coil), `Cards`, `Dialogs`, and the two fast-scrollers).

### UI conventions worth knowing
- **`PlaybackConnection` is provided via `LocalPlayback`** (CompositionLocal), set in `AltraRoot`. Screens read it with `LocalPlayback.current`.
- **`SongList`** is the workhorse for any song list — tap-to-play (replaces queue), overflow menu (play next / add to queue / add to playlist / favorite), optional A–Z fast-scroll rail.
- **Two distinct fast-scrollers** in `ui/components/`: `AlphabetScrollbar` (A–Z rail, for alphabetically-sorted browsers) and `DraggableScrollbar` (proportional thumb, for the play queue which has no alphabetical order).
- **Nested-Scaffold inset rule:** detail/queue/search/settings screens are their own `Scaffold` inside `MainScaffold`'s scaffold. To avoid double status/navigation-bar insets, they set **both** `Scaffold(contentWindowInsets = WindowInsets(0))` **and** `TopAppBar(windowInsets = WindowInsets(0))`. Replicate this on any new full-screen route with its own top bar, or you'll get blank strips above/below.
- **Album-art theming:** the Now Playing backdrop extracts a dominant color with Palette (`ui/nowplaying/DominantColor.kt`).
- **`NowPlayingScreen` is radio-aware**: `song` is naturally `null` while a radio station streams (a radio media id doesn't parse as a library song id), and `currentRadioStation`/`radioTrackTitle` from `PlaybackConnection` drive an `isRadio` branch throughout — station artwork/title in place of the pager, no seek bar (live stream, no duration), transport collapses to play/pause only (no prev/next/shuffle/repeat/favorite/queue), and a "Play History" toggle (only for `RadioService.supportsHistory` providers) swaps the artwork slot for a scrolling `RadioTrack` list instead of pushing new layout.

## Current scope / not yet implemented

Deliberately deferred (planned, stubbed in Settings where relevant): ID3 metadata editing, delete-from-device, lyrics, Bass Boost/Stereo Widening/Reverb/Preamp/Limiter/DSP plugins (the band Equalizer itself has shipped — see Architecture), custom skins, "download missing artwork". Album de-duplication is not applied (only artists are name-merged). Folder scoping targets **primary shared storage**; SD-card volumes are best-effort. Launcher icon is a generated adaptive icon placeholder.
