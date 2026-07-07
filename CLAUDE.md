# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

AltraPlayerMobile ("Altra Player") is a native Android **local music player** (Kotlin + Jetpack Compose, Material 3), modeled loosely on PlayerPro. It plays on-device audio (FLAC/MP3/WAV/etc.) with gapless playback via Media3/ExoPlayer, and browses the library by Artists / Albums / Songs / Genres / Playlists.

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
- No test suite exists yet; there is no lint gate configured. Verification is done by compiling (`assembleDebug`) and running on device/emulator.
- Toolchain is pinned in `gradle/libs.versions.toml` (version catalog): Gradle 8.13, AGP 8.13.2, Kotlin 2.0.21, KSP 2.0.21-1.0.28, Compose BOM 2024.10.01, Media3 1.4.1, Room 2.6.1, Coil 2.7.0, Nav-Compose 2.8.4. minSdk 24, compile/target 35.

All third-party libraries are **Apache-2.0** (Coil, `sh.calvin.reorderable`, AndroidX Room/Palette/Navigation/DataStore) — the project requires redistribution-safe licensing, so keep new dependencies permissively licensed.

## Architecture

Single-module app (`:app`), package root `com.altraplayer.mobile`. Manual DI, no Hilt/Dagger.

### Dependency wiring
- `AltraApp` (Application) owns an `AppContainer` (service locator) created once at startup, exposing three singletons: `MusicRepository`, `SettingsRepository`, `PlaybackConnection`. Reach it anywhere via the `Context.appContainer` extension.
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

### Playback (`playback/PlaybackConnection`)
The **single source of truth for playback state**. Holds one `MediaController` bound to `PlaybackService` (a Media3 `MediaSessionService` hosting ExoPlayer). Exposes StateFlows (isPlaying, current media id/index, position, shuffle, repeat, `queueMediaIds`) and the command surface (`playSongs`, `shufflePlay`, `playNext`, `addToQueue`, seek, reorder/remove queue, etc.). It also:
- increments play counts on media-item transitions,
- persists the queue to Room and restores it on launch (`restoreQueueIfEmpty`),
- emits `openNowPlaying` whenever fresh playback starts (`playSongs`/`shufflePlay`) — the UI observes this to auto-navigate to Now Playing. Enqueue-only actions deliberately do **not** emit.

### UI layer (`ui/`)
Compose + Navigation-Compose, all hosted by **`AltraRoot` → `MainScaffold`**:
- A **`ModalNavigationDrawer`** (hamburger, top-left) is the primary navigation for the five browsers. There is **no bottom navigation bar**; the bottom slot holds only the `MiniPlayer` (hidden on the Now Playing route).
- One `NavHost`, `startDestination = Routes.ARTISTS`. Route strings + arg helpers live in `Destinations.kt` (`Routes`, `TopDestination`). Playlist detail is keyed by a string: `user:<id>` or `smart:<key>` (`SmartPlaylist`).
- **`LibraryViewModel`** is hoisted once (in `MainActivity`) and passed to every screen. It owns the in-memory `LibrarySnapshot` and merges it with Room flows into derived StateFlows (sorted songs, albums, artists, genres, favorites, most/recently played, playlists). The scan is **settings-driven**: an `init` collector rescans whenever permission is granted and the folder/scan settings change. Also exposes the `shuffleAll*` builders (each defines a specific queue order, then calls `shufflePlay`) and all settings mutators.
- Screen groups: `ui/library/` (BrowserScreens = the 5 top-level lists; DetailScreens = album/artist/genre/playlist), `ui/nowplaying/`, `ui/queue/`, `ui/search/`, `ui/settings/`. Reusable pieces in `ui/components/` (`SongList` with per-row context menus, `MiniPlayer`, `Artwork` (Coil), `Cards`, `Dialogs`, and the two fast-scrollers).

### UI conventions worth knowing
- **`PlaybackConnection` is provided via `LocalPlayback`** (CompositionLocal), set in `AltraRoot`. Screens read it with `LocalPlayback.current`.
- **`SongList`** is the workhorse for any song list — tap-to-play (replaces queue), overflow menu (play next / add to queue / add to playlist / favorite), optional A–Z fast-scroll rail.
- **Two distinct fast-scrollers** in `ui/components/`: `AlphabetScrollbar` (A–Z rail, for alphabetically-sorted browsers) and `DraggableScrollbar` (proportional thumb, for the play queue which has no alphabetical order).
- **Nested-Scaffold inset rule:** detail/queue/search/settings screens are their own `Scaffold` inside `MainScaffold`'s scaffold. To avoid double status/navigation-bar insets, they set **both** `Scaffold(contentWindowInsets = WindowInsets(0))` **and** `TopAppBar(windowInsets = WindowInsets(0))`. Replicate this on any new full-screen route with its own top bar, or you'll get blank strips above/below.
- **Album-art theming:** the Now Playing backdrop extracts a dominant color with Palette (`ui/nowplaying/DominantColor.kt`).

## Current scope / not yet implemented

Deliberately deferred (planned, stubbed in Settings where relevant): ID3 metadata editing, delete-from-device, lyrics, EQ/DSP audio effects, custom skins, "download missing artwork". Album de-duplication is not applied (only artists are name-merged). Folder scoping targets **primary shared storage**; SD-card volumes are best-effort. Launcher icon is a generated adaptive icon placeholder.
