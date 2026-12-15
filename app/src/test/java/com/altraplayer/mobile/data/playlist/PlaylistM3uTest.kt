package com.altraplayer.mobile.data.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The test vectors from PLAYLIST_SPEC.md §8 (desktop AltraPlayer), translated from Windows
 * drives/shares to Android storage volumes: `D:\Music` -> `/storage/emulated/0/Music`,
 * a second drive -> an SD card volume `/storage/1234-ABCD`.
 */
class PlaylistM3uTest {
    private val root = "/storage/emulated/0"
    private val dir = "$root/Music/Playlists"

    // ── make ──────────────────────────────────────────────────────────────────

    @Test fun makeRelativeToPlaylistsFolder() =
        assertEquals("../Artist/Album/01 Song.flac", PlaylistM3u.makeLocation(dir, "$root/Music/Artist/Album/01 Song.flac"))

    @Test fun makeSameFolder() =
        assertEquals("x.mp3", PlaylistM3u.makeLocation(dir, "$dir/x.mp3"))

    @Test fun makeKeepsTrailingDots() =
        assertEquals("../Album.../x.mp3", PlaylistM3u.makeLocation(dir, "$root/Music/Album.../x.mp3"))

    @Test fun makeOnSdCardVolume() =
        assertEquals("../A/B/c.mp3", PlaylistM3u.makeLocation("/storage/1234-ABCD/Music/Playlists", "/storage/1234-ABCD/Music/A/B/c.mp3"))

    @Test fun makeOtherVolumeIsAbsolute() =
        assertEquals("/storage/1234-ABCD/Other/x.mp3", PlaylistM3u.makeLocation(dir, "/storage/1234-ABCD/Other/x.mp3"))

    // ── resolve ───────────────────────────────────────────────────────────────

    @Test fun resolveRelative() =
        assertEquals("$root/Music/Artist/Album/01 Song.flac", PlaylistM3u.resolveLocation(dir, "../Artist/Album/01 Song.flac"))

    @Test fun resolveBackslashes() =
        assertEquals("$root/Music/Artist/x.mp3", PlaylistM3u.resolveLocation(dir, "..\\Artist\\x.mp3"))

    @Test fun resolveKeepsTrailingDots() =
        assertEquals("$root/Music/Album.../x.mp3", PlaylistM3u.resolveLocation(dir, "../Album.../x.mp3"))

    @Test fun resolveVolumeRootRelative() =
        assertEquals("$root/Music/A/x.mp3", PlaylistM3u.resolveLocation(dir, "/Music/A/x.mp3"))

    @Test fun resolveFileUri() =
        assertEquals("$root/Music/A B/x.mp3", PlaylistM3u.resolveLocation(dir, "file:///storage/emulated/0/Music/A%20B/x.mp3"))

    @Test fun resolveNeverClimbsAboveVolume() =
        assertEquals("/storage/1234-ABCD/x.mp3", PlaylistM3u.resolveLocation("/storage/1234-ABCD/Music/Playlists", "../../../../x.mp3"))

    @Test fun resolveNeverClimbsAboveEmulatedUser() =
        assertEquals("$root/x.mp3", PlaylistM3u.resolveLocation(dir, "../../../../../../x.mp3"))

    @Test fun resolveAndroidAbsolute() =
        assertEquals("/storage/1234-ABCD/A/x.mp3", PlaylistM3u.resolveLocation(dir, "/storage/1234-ABCD/A/./x.mp3"))

    @Test fun resolveSpecAndroidExample() =
        assertEquals("$root/Music/Artist/Album/01 Song.flac", PlaylistM3u.resolveLocation(dir, "../Artist/Album/01 Song.flac"))

    @Test fun resolveWindowsOnlyPathsAreUnresolvable() {
        assertNull(PlaylistM3u.resolveLocation(dir, "E:\\Other\\x.mp3"))
        assertNull(PlaylistM3u.resolveLocation(dir, "\\\\nas\\Media\\x.mp3"))
        assertNull(PlaylistM3u.resolveLocation(dir, "file:///D:/Music/A%20B/x.mp3"))
    }

    @Test fun plusIsNotASpaceInFileUri() =
        assertEquals("$root/Music/A+B/x.mp3", PlaylistM3u.resolveLocation(dir, "file:///storage/emulated/0/Music/A+B/x.mp3"))

    @Test fun makeThenResolveRoundTrips() {
        val file = "$root/Music/Björk/Homogenic/01 Hunter.flac"
        assertEquals(file, PlaylistM3u.resolveLocation(dir, PlaylistM3u.makeLocation(dir, file)))
    }

    // ── names ─────────────────────────────────────────────────────────────────

    @Test fun sanitizeInvalidCharacters() =
        assertEquals("Rock_ 70's _ 80's_", PlaylistM3u.sanitizeName("Rock: 70's / 80's?"))

    @Test fun sanitizeTrailingDots() = assertEquals("Mix", PlaylistM3u.sanitizeName("Mix..."))

    @Test fun sanitizeEmpty() = assertEquals("Playlist", PlaylistM3u.sanitizeName("  ..  "))

    @Test fun uniqueNameSuffix() {
        assertEquals("Mix.m3u8", PlaylistM3u.uniqueFileName("Mix", ".m3u8", listOf("Other.m3u8")))
        assertEquals("Mix (2).m3u8", PlaylistM3u.uniqueFileName("Mix", ".m3u8", listOf("mix.M3U8")))
        assertEquals("Mix (3).m3u8", PlaylistM3u.uniqueFileName("Mix", ".m3u8", listOf("Mix.m3u8", "Mix (2).m3u8")))
    }

    // ── parse / format ────────────────────────────────────────────────────────

    @Test fun parseExtinfWithAttributes() {
        val item = PlaylistM3u.parse("#EXTM3U\n#EXTINF:123 tvg-id=\"x\",Art - Ti\nsong.mp3\n").single()
        assertEquals(123.0, item.durationSeconds!!, 0.0)
        assertEquals("Art", item.artist)
        assertEquals("Ti", item.title)
        assertEquals("song.mp3", item.location)
    }

    @Test fun parseExtinfTitleOnly() {
        val item = PlaylistM3u.parse("#EXTINF:-1,Only Title\r\nsong.mp3\r\n").single()
        assertNull(item.durationSeconds)
        assertNull(item.artist)
        assertEquals("Only Title", item.title)
    }

    @Test fun parseIgnoresOtherDirectivesAndKeepsDuplicates() {
        val items = PlaylistM3u.parse("#EXTM3U\n#PLAYLIST:x\n\na.mp3\n#EXTALB:y\na.mp3\n")
        assertEquals(listOf("a.mp3", "a.mp3"), items.map { it.location })
    }

    @Test fun formatMatchesDesktop() {
        val text = PlaylistM3u.format(
            listOf(
                M3uItem("../Björk/Homogenic/01 Hunter.flac", "Björk", "Hunter", 255.0),
                M3uItem("../Misc/track.mp3", null, "Only A Title", null),
            ),
        )
        assertEquals(
            "#EXTM3U\n#EXTINF:255,Björk - Hunter\n../Björk/Homogenic/01 Hunter.flac\n" +
                "#EXTINF:-1,Only A Title\n../Misc/track.mp3\n",
            text,
        )
    }

    // ── encoding ──────────────────────────────────────────────────────────────

    @Test fun decodeStripsBom() {
        val (text, utf8) = PlaylistM3u.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte()), "x.m3u8")
        assertEquals("a", text)
        assertTrue(utf8)
    }

    @Test fun decodeLatin1M3u() {
        val (text, utf8) = PlaylistM3u.decode(byteArrayOf('B'.code.toByte(), 0xF6.toByte()), "x.m3u")
        assertEquals("Bö", text)
        assertFalse(utf8)
        assertEquals(2, PlaylistM3u.encode(text, utf8).size) // written back as Latin-1
        assertEquals(3, PlaylistM3u.encode("$text", true).size)
    }

    @Test fun encodeLatin1FallsBackToUtf8WhenNeeded() =
        assertEquals("€".toByteArray(Charsets.UTF_8).size, PlaylistM3u.encode("€", false).size)

    // ── save-time normalisation (§4.3) ──────────────────────────────────────
    // What LibraryPlaylistStore.canonicalize does per entry: resolve, match, then make the line
    // from the matched song's real path.

    private fun canonical(line: String, index: SongPathIndex, paths: Map<Long, String>): String? =
        PlaylistM3u.resolveLocation(dir, line)?.let(index::find)?.let { PlaylistM3u.makeLocation(dir, paths.getValue(it)) }

    @Test fun resolvedForeignLinesBecomeCanonical() {
        val paths = mapOf(1L to "$root/Music/Artist/Album/01 Song.flac")
        val index = SongPathIndex(paths)
        val expected = "../Artist/Album/01 Song.flac"
        assertEquals(expected, canonical("/storage/emulated/0/Music/Artist/Album/01 Song.flac", index, paths))
        assertEquals(expected, canonical("..\\Artist\\Album\\01 Song.flac", index, paths))
        assertEquals(expected, canonical("../artist/ALBUM/01 song.flac", index, paths)) // real spelling wins
        assertEquals(expected, canonical("file:///storage/emulated/0/Music/Artist/Album/01%20Song.flac", index, paths))
        assertEquals(expected, canonical("/Music/Artist/Album/01 Song.flac", index, paths))
    }

    @Test fun unmatchedLinesHaveNoCanonicalForm() {
        val paths = mapOf(1L to "$root/Music/A/x.flac")
        val index = SongPathIndex(paths)
        assertNull(canonical("../Not/Synced/Yet.flac", index, paths))
        assertNull(canonical("\\\\nas\\Media\\Music\\A\\x.flac", index, paths)) // UNC: can't open on Android
    }

    // ── matching ──────────────────────────────────────────────────────────────

    @Test fun matchExactThenCaseInsensitiveThenNfc() {
        val nfd = "$root/Music/Bjo\u0308rk/x.flac"
        val index = SongPathIndex(mapOf(1L to "$root/Music/A/x.flac", 2L to nfd))
        assertEquals(1L, index.find("$root/Music/A/x.flac"))
        assertEquals(1L, index.find("$root/music/a/X.FLAC"))
        assertEquals(2L, index.find("$root/Music/Bj\u00F6rk/x.flac"))
        assertNull(index.find("$root/Music/B/x.flac"))
    }
}
