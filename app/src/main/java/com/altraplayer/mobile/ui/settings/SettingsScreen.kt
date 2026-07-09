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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.ArtistViewMode
import com.altraplayer.mobile.data.ThemeMode
import com.altraplayer.mobile.data.resolveFolderSelection
import com.altraplayer.mobile.ui.LibraryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    library: LibraryViewModel,
    onBack: () -> Unit,
    onOpenEqualizer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by library.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editingToken by remember { mutableStateOf(false) }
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
            SectionHeader("Audio (planned)")
            listOf("Bass Boost", "Stereo Widening", "Reverb", "Preamp", "Limiter", "DSP plugins")
                .forEach { name ->
                    ListItem(
                        headlineContent = { Text(name) },
                        supportingContent = { Text("Coming soon") },
                    )
                }
        }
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
