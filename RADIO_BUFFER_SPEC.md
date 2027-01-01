# RADIO_BUFFER_SPEC.md: radio rewind buffer (mobile reference, desktop handoff)

While a radio station plays, the last N minutes are recorded so the listener can pause, rewind and
return to live. It is built in the Android app (this repo). This file is for building the same feature
in desktop AltraPlayer (`AltraPlayer`).

- **Sections 1-3** describe behaviour and algorithms that should match on both apps.
- **Section 4** is a proposed desktop design. It comes from reading the desktop source and the BASS help
  file; none of it has been built or run.
- Nothing is exchanged between the apps, so unlike `PLAYLIST_SPEC.md` there is no file format to keep
  compatible. Only the remote protocol is shared (section 5).

The mobile code is on branch `radio-rewind-buffer` until it is merged. Paths below are relative to
`app/src/main/java/com/altraplayer/mobile/`.

| Mobile file | What it is | Port? |
|---|---|---|
| `playback/radiobuffer/AudioFrameParser.kt` | Splits the byte stream into whole AAC (ADTS) / MP3 frames | Yes, near line for line |
| `playback/radiobuffer/IcyDemuxer.kt` | Separates audio from ICY metadata | Yes, near line for line |
| `playback/radiobuffer/SegmentWindow.kt` | Sliding window of segments, title timeline | Yes, without `playlist()` |
| `playback/radiobuffer/RadioRewind.kt` | "Behind live" maths for the UI | Yes, near line for line |
| `playback/radiobuffer/RadioRecording.kt` | Connection, reconnects, segment files | Yes, adapted to `HttpClient` |
| `playback/radiobuffer/RadioBuffer.kt` | Feeds the recording to ExoPlayer as local HLS | No, Android only (see 4.2) |
| `PlaybackService.kt`, "Radio buffer" section | Start, suspend, discard, title ticker | Port the rules, not the code |
| `ui/nowplaying/NowPlayingScreen.kt`, `RadioSeekBar` | Rewind bar | Port the behaviour |

Tests: `app/src/test/java/com/altraplayer/mobile/playback/radiobuffer/RadioBufferTest.kt`. They are plain
input/output cases for the first four files and should be ported with them.

---

## 1. Behaviour

**Setting.** Buffer length 0-60 minutes, default 30. 0 turns the feature off and plays the station
directly. A new length applies to the current recording at the next segment; changing to or from 0 applies
to the next station started.

| Action | Result |
|---|---|
| Play a station | New empty recording, playback at live |
| Switch station | Old recording deleted, new one starts |
| Choose the station already loaded | Just resumes; the buffer is kept |
| Pause | Playback holds its place, **recording continues** |
| Paused for too long | When the buffer is full and the paused position is within 30 s of being dropped, recording is suspended. The place and the audio are kept |
| Play after that | Playback continues from the same place and recording restarts. What aired in between is missing |
| Stop | Playback and recording stop, buffer deleted. The station stays loaded and Play reconnects at live |
| Return to the music queue, or play a song | Recording stops, buffer deleted |
| App exits | Buffer deleted. Leftovers from a crash are deleted at the next start |

**Controls.**
- Seek bar: right end is live, left end is the oldest audio. Its range is the audio *actually buffered*,
  not the configured length. A station that has just started shows a full bar at live.
- Back 30 s and forward 30 s. Forward is disabled at live; back is disabled until more than 10 s is available.
- "Go live", which reads "LIVE" when already there.
- Label: `-m:ss` when behind, `m:ss available` at live.
- Stop, next to play/pause, disabled when nothing is streaming or recording.
- With the buffer set to 0 the bar and the 30 s buttons are hidden.

**Track title** is the one for the audio *being heard*, not what the station is airing now.

## 2. Recording

**One connection.** The recorder makes the only connection to the station; the player reads the recording.

1. `GET` the stream with `Icy-MetaData: 1` and `Accept-Encoding: identity` (compression would break the
   metadata interval). Connect timeout 10 s, read timeout 15 s. Mobile sends no `Range` header and accepts only 200.
2. `icy-metaint` gives the audio bytes between metadata blocks (absent or 0 = none). Each block is one
   length byte times 16, then text. Decode as strict UTF-8, falling back to Latin-1. Match `StreamTitle='(.*?)';`
   so that apostrophes in titles survive. (The desktop `ParseIcyTitle` stops at the first `'`, which
   truncates "Don't Stop".)
3. Split the audio into frames. The stream can be joined mid-frame, and sync bytes occur inside audio, so
   trust the first frame only when a second matching header follows it. After corruption, resynchronise the same way.
4. Collect whole frames until they total at least 2 s, then write one segment file. Frame duration is
   `samples / sampleRate` from the header. Concatenated segments are exactly the original frames.

**Timeline.** Times are microseconds of *recorded audio* since the recording began, not clock time, so a
dropout or a suspended recording leaves no hole.

**Window.** Drop the oldest segment while what remains is still at least the configured length, never going
below 5 segments. Keep the last 15 dropped segments' files and start times readable, because the player may
be about to read one.

**Titles.** Store `(time, title)` pairs at the time of the audio they arrived with, skipping repeats. When the
window slides, keep the title already playing at its start.

**Failures.**

| Case | Handling |
|---|---|
| Connection drops | Reconnect after 1, 2, 4, 8, then 16 s; the count resets once audio arrives |
| No audio at all after 3 attempts | Failed |
| No audio for over 5 minutes | Failed |
| HTTP 4xx, or 256 KB with no recognisable frame | Failed at once |

After a failure, Play tries again.

**Threading.** A recorder that has been stopped must not write after its successor starts: each connection
run is a session object, and publishing checks under the lock that it is still the current one. Close the
connection and delete files off the UI thread.

**Size.** 128 kbps is about 29 MB for 30 minutes; 160 kbps is about 72 MB for 60.

## 3. Rewind maths

Measure everything as **time behind live**. A position in the window changes meaning as the window slides.

| Constant | Value | Meaning |
|---|---|---|
| `LIVE_TOLERANCE_MS` | 10 s | Seeking this close to live goes to live |
| `LEAVE_LIVE_MS` | 25 s | Playback that *was* live counts as live until it lags by more than this |
| `OLDEST_MARGIN_MS` | 4 s | Never offer the very oldest audio; it is about to be dropped |
| `RADIO_EDGE_MS` | 30 s | Suspend a paused recording this close to the start of a full buffer |

The two live thresholds matter. With a single 10 s cutoff the bar flipped between live and not live every
couple of seconds on the first station started: live advances a segment at a time, playback moves smoothly,
and a station's opening burst starts playback about 10 s back. A newly started station counts as "was live".

## 4. Proposed desktop design

### 4.1 Today

- `BassAudioEngine.PlayRadio` opens the url with `Bass.CreateStream(url, ..., Decode | Float)` and adds it to the mixer.
- `PositionSeconds` / `DurationSeconds` return 0 for radio and `Seek` does nothing useful there.
- Titles come from BASS's metadata sync.
- `PlayerViewModel.TransportEnabled` is false in radio mode, which disables Stop and the position slider.
- `BassAudioEngine.Stop` on radio already tears the stream down.

### 4.2 Feeding the recording to BASS

Mobile plays the recording through a local HLS playlist only because ExoPlayer cannot seek an endless stream.
BASS does not need that. Suggested instead:

- Create the radio source with `BASS_StreamCreateFileUser`, system `STREAMFILE_BUFFER`, flags `Decode | Float`
  (in ManagedBass 4.0.2: `Bass.CreateStream(StreamSystem.Buffer, flags, FileProcedures, user)`), and callbacks reading consecutive segment files from a chosen start segment. Add it to the mixer as now, so
  volume, balance and the visualizer keep working.
- Length callback returns 0 (unknown). Per the BASS help, that makes it stream in blocks, so **BASS cannot seek it**.
- The read callback runs on its own BASS thread and may wait for data; the help says to wait when none is
  available but more is expected. Wait there for the next segment. Returning 0 ends the stream.
- **Seek = create a new stream** starting at the target segment, then swap it into the mixer. Segments start on
  frame boundaries, so any one can be a starting point. Accuracy is one segment (about 2 s).
- **Position** = start time of the stream's first segment + seconds decoded since. Use the source's channel
  position, not bytes read, since BASS reads ahead. `BassMix.ChannelGetPosition` allows for mixer buffering.
- **Live** = about 3 segments (6 s) before the newest audio, as on mobile. Starting closer risks stalling.
- **Title** = the recording's title at that position, polled about once a second and raised through the existing
  `StreamTitleChanged`. The BASS metadata syncs are then only needed when the buffer is 0.

With the buffer at 0, keep the current `PlayRadio(url)` path unchanged.

### 4.3 Things to watch

- **Freeing a stream while its read callback is waiting** could deadlock. Signal the reader to return before
  `StreamFree`, and do not hold `_gate` while the callback could need it.
- Create the stream outside `_gate` and off the UI thread, as `PlayRadio` does, once 2 segments exist.
- Keep the callback delegates rooted for the life of the stream, like the existing sync delegates.
- If playback falls off the start of the window, continue from the oldest audio.
- `bass_aac.dll` is still needed for KEXP and KING. Check that it accepts a user-file stream promptly, and does
  not fall through to Media Foundation (the 40 s start in `ARCHITECTURE.md`).
- `ARCHITECTURE.md` says KEXP/KING deliver in real time with no burst. Mobile captures saw roughly 8-10 s of audio
  arrive in the first 0.5-2 s. Measure it: without a burst, waiting for 2 segments adds about 4 s before sound.
- Put segments under `%LOCALAPPDATA%` or the temp folder, not `AppPaths.DataFolder`, which is roaming `%APPDATA%`.
- Startup cleanup must not delete the buffer of a second running instance, if that is possible.
- Windows sleep stops recording while paused. Whether to prevent sleep is an open question (section 6).

### 4.4 Where it plugs in

| Area | Change |
|---|---|
| New `Audio/RadioBuffer/` (suggested) | Ports of the five Kotlin files |
| `Audio/IAudioEngine.cs`, `BassAudioEngine.cs` | Buffered radio source, behind-live / available values, seek, suspend, discard |
| `Playback/PlaybackController.cs` | Radio seek, skip, go live, stop; keep Pause recording |
| `ViewModels/RadioViewModel.cs` | Rewind state and commands; choosing the current station resumes it |
| `ViewModels/PlayerViewModel.cs` | Enable Stop in radio mode; `ClockText` could show time behind live |
| `Views/NowPlayingView.xaml` | Bar, 30 s buttons, Go live, Stop |
| Options and `UserSettingsService` | Buffer length 0-60, default 30 |

**Stop** should leave the station displayed, with Play reconnecting. `RadioConnectionState.Paused` plus
`PlaybackController.PendingRadioResume` already do this for the startup restore and look reusable. Note that
`PlaybackController.ResumeFromRadio` returns early when radio is not active, so "Resume Queue" needs checking
after a Stop.

### 4.5 Suggested order

1. Port the pure classes and their tests. No test project was found in the desktop repo, so one is needed, or another way to run them.
2. Recorder on its own: record each provider for a minute and check that the concatenated segments match the captured audio frames.
3. Buffered playback at live, with titles. Compare start time with today's.
4. Seek, pause, suspend and stop.
5. UI and setting.
6. Update `CLAUDE.md` and `ARCHITECTURE.md` there.

## 5. Remote control

The protocol has **no rewind commands or fields** and this feature did not add any. Current mobile behaviour on buffered radio:

- `pause` keeps recording; `play` / `toggle` resume, reconnecting if stopped.
- `stop` pauses and jumps to live. It does **not** delete the buffer, unlike the in-app Stop button.
- `status.position` / `duration` are raw positions in the sliding window, and `seek` takes the same. This is a
  side effect, not a designed interface, and has not been tested with the remotes. Desktop sends 0 for both today.

Any addition must be made in both apps together.

## 6. Status and open questions

**Checked on mobile:** unit tests; about 33 s captures of KEXP (AAC), KING FM (AAC) and a SomaFM station (MP3),
where the parser output was byte-identical to the input audio; seeking, skipping, go live, and pause then swipe
away, on a phone by the user.

**Not yet confirmed on a phone:** the Stop button, the seek bar fix in section 3, a pause long enough to fill the
buffer, and listening for clicks at segment joins.

**To decide for desktop:**
1. Should a paused, recording station keep Windows awake?
2. Should the remote `stop` delete the buffer, in both apps?
3. Should the remotes get rewind controls?

**Not worth porting:** wake and Wi-Fi locks, foreground notification, swipe-away handling, the HLS wrapper, and
"keep screen on while plugged in", which is a separate mobile setting.
