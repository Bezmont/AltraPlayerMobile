package com.altraplayer.mobile.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.BuildConfig
import com.altraplayer.mobile.data.ArtistViewMode
import com.altraplayer.mobile.data.KEEP_SCREEN_ALWAYS
import com.altraplayer.mobile.data.ThemeMode
import com.altraplayer.mobile.data.resolveFolderSelection
import com.altraplayer.mobile.ui.LibraryViewModel
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private const val SOURCE_URL = "https://github.com/Bezmont/AltraPlayerMobile"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    library: LibraryViewModel,
    onBack: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by library.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editingToken by remember { mutableStateOf(false) }
    var choosingScreenTime by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            resolveFolderSelection(context, uri)?.let { library.setMusicFolder(it) }
        }
    }
    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader("Appearance")
            ThemeMode.entries.forEach { mode ->
                Row(
                    selected = settings.themeMode == mode,
                    label = mode.name.lowercase().replaceFirstChar { it.uppercase() },
                    onClick = { library.setThemeMode(mode) },
                )
            }
            SwitchRow(
                title = "Dynamic colors",
                subtitle = "Use Material You colors from your wallpaper (Android 12+)",
                checked = settings.dynamicColor,
                onChange = { library.setDynamicColor(it) },
            )
            SwitchRow(
                title = "Grid view for albums",
                subtitle = null,
                checked = settings.gridView,
                onChange = { library.setGridView(it) },
            )
            Text(
                "Artist screen",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
            )
            ArtistViewMode.entries.forEach { mode ->
                Row(
                    selected = settings.artistViewMode == mode,
                    label = mode.label,
                    onClick = { library.setArtistViewMode(mode) },
                )
            }

            ListItem(
                headlineContent = { Text("Keep screen on while charging") },
                supportingContent = {
                    Text(
                        keepScreenOnLabel(settings.keepScreenOnMinutes) +
                            if (settings.keepScreenOnMinutes > 0) " after the last touch, while the app is open" else "",
                    )
                },
                modifier = Modifier.clickable { choosingScreenTime = true },
            )
            if (settings.keepScreenOnMinutes != 0) {
                SwitchRow(
                    title = "Only while playing",
                    subtitle = "Use Android's screen timeout when paused or stopped",
                    checked = settings.keepScreenOnOnlyPlaying,
                    onChange = { library.setKeepScreenOnOnlyPlaying(it) },
                )
            }

            HorizontalDivider()
            SectionHeader("Library")
            ListItem(
                headlineContent = { Text("Music folder") },
                supportingContent = {
                    Text(
                        settings.musicFolderName?.let { "Library folder: $it" }
                            ?: "Not selected — choose a folder to build your library",
                    )
                },
                leadingContent = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                trailingContent = {
                    if (settings.hasMusicFolder) {
                        IconButton(onClick = { library.clearMusicFolder() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear folder")
                        }
                    }
                },
                modifier = Modifier.clickable { folderPicker.launch(null) },
            )
            SwitchRow(
                title = "Ignore short tracks",
                subtitle = "Skip clips under 5 seconds when scanning",
                checked = settings.ignoreShortTracks,
                onChange = { library.setIgnoreShortTracks(it) },
            )
            ListItem(
                headlineContent = { Text("Rescan library") },
                supportingContent = { Text("Re-read audio files from the chosen folder") },
                modifier = Modifier.clickable { library.refresh() },
            )

            HorizontalDivider()
            SectionHeader("Playback")
            SwitchRow(
                title = "Resume on headset connect",
                subtitle = null,
                checked = settings.resumeOnHeadsetConnect,
                onChange = { library.setResumeOnHeadset(it) },
            )
            SwitchRow(
                title = "Turn off shuffle when picking from queue",
                subtitle = "Choosing a track in the play queue continues in queue order from there",
                checked = settings.queuePickDisablesShuffle,
                onChange = { library.setQueuePickDisablesShuffle(it) },
            )
            SwitchRow(
                title = "Turn off shuffle when reordering queue",
                subtitle = "Dragging a track in the play queue makes playback follow the new queue order",
                checked = settings.queueReorderDisablesShuffle,
                onChange = { library.setQueueReorderDisablesShuffle(it) },
            )
            SwitchRow(
                title = "Pinch to zoom artwork",
                subtitle = "Pinch the Now Playing artwork to zoom in full screen; it stays zoomed until you pinch back out or tap X",
                checked = settings.artworkZoomEnabled,
                onChange = { library.setArtworkZoomEnabled(it) },
            )

            HorizontalDivider()
            SectionHeader("Radio")
            RadioBufferRow(
                minutes = settings.radioBufferMinutes,
                onChange = { library.setRadioBufferMinutes(it) },
            )

            HorizontalDivider()
            SectionHeader("Remote control")
            SwitchRow(
                title = "Enable remote control",
                subtitle = "Let a remote on your network control playback over WebSocket",
                checked = settings.remoteEnabled,
                onChange = { library.setRemoteEnabled(it) },
            )
            if (settings.remoteEnabled) {
                val ips = remember { localIpv4Addresses() }
                val addressText = if (ips.isEmpty()) {
                    "No network connection"
                } else {
                    ips.joinToString(", ") { "$it:${settings.remotePort}" }
                }
                ListItem(
                    headlineContent = { Text("This device") },
                    supportingContent = { Text(addressText) },
                )
                ListItem(
                    headlineContent = { Text("Pairing code") },
                    supportingContent = {
                        Text(
                            settings.remoteToken.ifEmpty { "—" } + "  ·  tap to edit",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    trailingContent = {
                        TextButton(onClick = { library.regenerateRemoteToken() }) { Text("Regenerate") }
                    },
                    modifier = Modifier.clickable { editingToken = true },
                )
            }

            HorizontalDivider()
            SectionHeader("Audio")
            ListItem(
                headlineContent = { Text("Equalizer") },
                supportingContent = { Text("Bands, presets, on/off") },
                modifier = Modifier.clickable { onOpenEqualizer() },
            )

            HorizontalDivider()
            SectionHeader("About")
            AboutSection(onOpenLicenses)
        }
    }

    if (choosingScreenTime) {
        AlertDialog(
            onDismissRequest = { choosingScreenTime = false },
            title = { Text("Keep screen on while charging") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    KEEP_SCREEN_ON_CHOICES.forEach { minutes ->
                        Row(
                            selected = settings.keepScreenOnMinutes == minutes,
                            label = keepScreenOnLabel(minutes),
                            onClick = {
                                library.setKeepScreenOnMinutes(minutes)
                                choosingScreenTime = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosingScreenTime = false }) { Text("Cancel") }
            },
        )
    }

    if (editingToken) {
        var code by remember { mutableStateOf(settings.remoteToken) }
        AlertDialog(
            onDismissRequest = { editingToken = false },
            title = { Text("Pairing code") },
            text = {
                Column {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.trim() },
                        singleLine = true,
                        label = { Text("Code") },
                    )
                    Text(
                        "Must match the code the remote sends.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { library.setRemoteToken(code); editingToken = false },
                    enabled = code.isNotBlank(),
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingToken = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun Row(selected: Boolean, label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { RadioButton(selected = selected, onClick = onClick) },
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick),
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!checked) },
    )
}

private val KEEP_SCREEN_ON_CHOICES = listOf(0, 2, 5, 10, 15, 30, 60, 120, KEEP_SCREEN_ALWAYS)

private fun keepScreenOnLabel(minutes: Int): String = when (minutes) {
    0 -> "Use Android's screen timeout"
    KEEP_SCREEN_ALWAYS -> "Always on"
    60 -> "1 hour"
    120 -> "2 hours"
    else -> "$minutes minutes"
}

/** 0–60 minutes in steps of 5; saved when the thumb is released. */
@Composable
private fun RadioBufferRow(minutes: Int, onChange: (Int) -> Unit) {
    var value by remember(minutes) { mutableFloatStateOf(minutes.toFloat()) }
    val shown = value.roundToInt()
    ListItem(
        headlineContent = { Text("Rewind buffer") },
        supportingContent = {
            Column {
                Text(
                    if (shown == 0) {
                        "Off. Stations play directly, with nothing kept."
                    } else {
                        "Keeps the last $shown minutes of the station you're playing, up to about " +
                            "${shown * 2} MB. Recording continues while paused, for up to that long."
                    },
                )
                Slider(
                    value = value,
                    onValueChange = { value = it },
                    onValueChangeFinished = { onChange(value.roundToInt()) },
                    valueRange = 0f..60f,
                    steps = 11,
                )
                Text(
                    "Turning the buffer on or off applies the next time you switch station.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}

/** Non-loopback IPv4 addresses of up interfaces — shown so the user knows where to point a remote. */
private fun localIpv4Addresses(): List<String> = buildList {
    try {
        for (ni in java.net.NetworkInterface.getNetworkInterfaces()) {
            if (!ni.isUp || ni.isLoopback) continue
            for (addr in ni.inetAddresses) {
                if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) add(addr.hostAddress ?: continue)
            }
        }
    } catch (_: Exception) {
        // best-effort — an empty list is fine
    }
}

/**
 * Version, build and install details. "Built" comes from the running code itself; "Installed"
 * is when the package manager last installed the APK. Android Studio's optimised deploy (Android
 * 11+) can push new code without a real install, and a system update wipes that code again —
 * so a build newer than the install means the running code is temporary, and we say so.
 */
@Composable
private fun AboutSection(onOpenLicenses: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val info = remember {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
    }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val built = BuildConfig.BUILD_TIME_MILLIS
    val installed = info?.lastUpdateTime ?: 0L
    // A real install always happens after the build it installs; a small slack covers clock skew.
    val temporary = installed in 1 until built - 60_000

    ListItem(
        headlineContent = { Text("Version") },
        supportingContent = {
            Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.GIT_COMMIT}")
        },
    )
    ListItem(
        headlineContent = { Text("Built") },
        supportingContent = { Text(format.format(Date(built))) },
    )
    ListItem(
        headlineContent = { Text("Installed") },
        supportingContent = {
            Column {
                Text(if (installed > 0) format.format(Date(installed)) else "Unknown")
                if (temporary) {
                    Text(
                        "This build was pushed by Android Studio without a full install. " +
                            "A system update or cache clean will revert it to the installed version.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
    )
    ListItem(
        headlineContent = { Text("Source code") },
        supportingContent = { Text("Free software under the GNU AGPL v3.0, with no warranty") },
        modifier = Modifier.clickable { runCatching { uriHandler.openUri(SOURCE_URL) } },
    )
    ListItem(
        headlineContent = { Text("Open-source licenses") },
        modifier = Modifier.clickable { onOpenLicenses() },
    )
}
