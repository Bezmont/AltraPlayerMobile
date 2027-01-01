package com.altraplayer.mobile.ui.radio

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioStation
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.RadioViewModel
import com.altraplayer.mobile.ui.MiniPlayerBarHeight
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.components.MediaRow

/**
 * The Radio browser. Portrait is a single column — a provider selector on top,
 * the station list below — and tapping a station starts it streaming and opens
 * Now Playing via [onOpenStation].
 *
 * Landscape is two-pane: the same list on the left, the streaming station's
 * artwork/title/now-playing on the right (above the mini player, which the
 * scaffold confines to that column). A tap there only switches stations without
 * leaving the browser — the mini player is the way into full-screen Now Playing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RadioScreen(
    radio: RadioViewModel,
    onOpenStation: (RadioStation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val stations by radio.stations.collectAsStateWithLifecycle()
    val isLoading by radio.isLoading.collectAsStateWithLifecycle()
    val error by radio.error.collectAsStateWithLifecycle()
    val selectedService by radio.selectedService.collectAsStateWithLifecycle()
    val favorites by radio.favorites.collectAsStateWithLifecycle()
    val playback = LocalPlayback.current
    val currentStation by playback.currentRadioStation.collectAsStateWithLifecycle()
    val radioTrackTitle by playback.radioTrackTitle.collectAsStateWithLifecycle()
    val isPlaying by playback.isPlaying.collectAsStateWithLifecycle()
    val canStop by playback.canStopRadio.collectAsStateWithLifecycle()
    // Anything loaded (station or library track) means the mini player is showing.
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Landscape shows the station right here in the second pane, so a tap plays
    // it and stays put; portrait has nowhere to show it but Now Playing.
    val openStation: (RadioStation) -> Unit = { station -> if (!landscape) onOpenStation(station) }

    // Load the directory once when the browser first appears, then resume the last
    // station played (unless one is already streaming).
    LaunchedEffect(Unit) {
        if (stations.isEmpty()) radio.load()
        radio.resumeLastStation()
    }

    // Single-station providers (KEXP, Classical KING) start playing as soon as
    // they're selected, so open Now Playing the same way a station tap would.
    LaunchedEffect(Unit) {
        radio.autoOpenStation.collect { station -> openStation(station) }
    }

    // The provider selector + station list: the whole screen in portrait, the
    // left pane in landscape.
    val browser: @Composable (Modifier) -> Unit = { browserModifier ->
    Column(browserModifier.fillMaxSize()) {
        ServiceSelector(
            services = radio.services,
            selected = selectedService,
            onSelect = { radio.selectService(it) },
        )
        when {
            stations.isEmpty() && isLoading ->
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            stations.isEmpty() ->
                Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            error ?: "No stations available.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { radio.load(forceRefresh = true) }, modifier = Modifier.padding(top = 12.dp)) {
                            Text("Retry")
                        }
                    }
                }
            else -> {
                // Starred stations float to a Favorites section at the top; the
                // rest follow under All stations.
                val favStations = stations.filter { radio.favoriteKey(it) in favorites }
                val otherStations = stations.filter { radio.favoriteKey(it) !in favorites }
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if (favStations.isNotEmpty()) {
                        sectionHeader("Favorites")
                        stationRows(favStations, favorites, currentStation?.id, isPlaying, canStop, radio) { station ->
                            radio.play(station)
                            openStation(station)
                        }
                        sectionHeader("All stations")
                    }
                    stationRows(otherStations, favorites, currentStation?.id, isPlaying, canStop, radio) { station ->
                        radio.play(station)
                        openStation(station)
                    }
                }
            }
        }
    }
    }

    if (!landscape) {
        browser(modifier)
    } else {
        // Two-pane: list on the left, the streaming station on the right. The
        // mini player overlays the right column (see MainScaffold), so only that
        // pane reserves its height.
        val miniReserve = if (currentMediaId != null) MiniPlayerBarHeight else 0.dp
        Row(modifier.fillMaxSize()) {
            browser(Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.weight(1f).fillMaxHeight().padding(bottom = miniReserve)) {
                CurrentStationPane(
                    currentStation,
                    radioTrackTitle,
                    isPlaying,
                    canStop,
                    onTogglePlayPause = playback::togglePlayPause,
                    onStop = playback::stopRadio,
                )
            }
        }
    }
}

/**
 * Right pane of the landscape browser: the station currently streaming — its
 * artwork, title and live track — or a prompt when nothing is playing yet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CurrentStationPane(
    station: RadioStation?,
    trackTitle: String?,
    isPlaying: Boolean,
    canStop: Boolean,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
) {
    if (station == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "Pick a station to start listening.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Artwork(
            uri = station.imageUrl?.let { Uri.parse(it) },
            modifier = Modifier.fillMaxWidth(0.7f).aspectRatio(1f),
        )
        Text(
            station.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).basicMarquee(),
        )
        // Same fallback chain as Now Playing: the live ICY title, then whatever
        // the provider last reported, then just the service name.
        Text(
            trackTitle?.takeIf { it.isNotBlank() }
                ?: station.lastPlaying?.takeIf { it.isNotBlank() }
                ?: RadioService.fromId(station.serviceId).displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).basicMarquee(),
        )
        Row {
            PlayPauseButton(isPlaying, onTogglePlayPause)
            StopButton(enabled = canStop, onStop)
        }
    }
}

@Composable
private fun PlayPauseButton(isPlaying: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Ends the stream and deletes its rewind buffer, where pause keeps recording. */
@Composable
private fun StopButton(enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            Icons.Filled.Stop,
            contentDescription = "Stop",
            tint = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

/** A small section label inside the station list. */
private fun LazyListScope.sectionHeader(text: String) {
    item(key = "header_$text") {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
        )
    }
}

/** Station rows with a trailing favorite (star) toggle, plus play/pause and stop on the current one. */
private fun LazyListScope.stationRows(
    stations: List<RadioStation>,
    favorites: Set<String>,
    selectedId: String?,
    isPlaying: Boolean,
    canStop: Boolean,
    radio: RadioViewModel,
    onClick: (RadioStation) -> Unit,
) {
    items(stations, key = { it.id }) { station ->
        val isFav = radio.favoriteKey(station) in favorites
        MediaRow(
            artworkUri = station.imageUrl?.let { Uri.parse(it) },
            title = station.title,
            subtitle = station.description,
            selected = station.id == selectedId,
            onClick = { onClick(station) },
            trailingContent = {
                if (station.id == selectedId) {
                    PlayPauseButton(isPlaying, onClick = radio.playback::togglePlayPause)
                    StopButton(enabled = canStop, onClick = radio.playback::stopRadio)
                }
                IconButton(onClick = { radio.toggleFavorite(station) }) {
                    Icon(
                        if (isFav) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (isFav) "Unfavorite ${station.title}" else "Favorite ${station.title}",
                        tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }
}

/** Provider dropdown (SomaFM today). Full-width on top of the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceSelector(
    services: List<RadioService>,
    selected: RadioService,
    onSelect: (RadioService) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        OutlinedTextField(
            value = selected.displayName,
            onValueChange = {},
            readOnly = true,
            label = { Text("Radio service") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            services.forEach { service ->
                DropdownMenuItem(
                    text = { Text(service.displayName) },
                    onClick = { expanded = false; onSelect(service) },
                )
            }
        }
    }
}
