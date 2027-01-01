<img src="docs/icon.png" alt="Altra Player icon" width="128">

# Altra Player (mobile)

A native Android music player for the audio files on your phone, with internet radio built in. This is the mobile counterpart of the Altra Player desktop app.

## Features

- Gapless playback of FLAC, MP3, WAV and other formats, from a folder you choose
- Browse by artist, album, song, genre or playlist, with search and fast scrolling
- M3U playlists kept as ordinary files in your music folder
- Internet radio: SomaFM, KEXP and Classical KING FM, with pause and rewind of up to an hour
- Five-band equalizer, embedded lyrics and a drag-to-reorder play queue
- Android Auto support
- Optional remote control over your local network (off by default)

## Install

Download the APK from [Releases](https://github.com/Bezmont/AltraPlayerMobile/releases) and open it on your phone. It needs Android 7.0 or later. Android will ask you to allow installs from the app you opened it with.

For Android Auto, turn on **Unknown sources** in Android Auto's developer settings.

## Build

Open the project in Android Studio and run it, or build from a terminal with JDK 17 or later:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

`CLAUDE.md` describes the architecture in detail.

## License

Copyright (C) 2026 Jezric Software [https://jezric.com/software](https://jezric.com/software)

Altra Player is free software under the [GNU Affero General Public License v3.0](LICENSE). It comes with no warranty. Third-party software is credited in [third_party_notices.txt](app/src/main/assets/third_party_notices.txt), also shown in the app under Settings → About.

Altra Player is not affiliated with or endorsed by SomaFM, KEXP or Classical KING FM. Station names belong to their owners.
