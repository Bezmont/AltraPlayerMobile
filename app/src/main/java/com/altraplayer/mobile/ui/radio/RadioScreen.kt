package com.altraplayer.mobile.ui.radio

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioStation
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.RadioViewModel
import com.altraplayer.mobile.ui.components.MediaRow

/**
 * The Radio browser: a provider selector on top and the selected provider's
 * station list below (same single-column layout in both orientations — Now
 * Playing, not this screen, is where a station's now-playing view lives).
 * Tapping a station starts it streaming and opens Now Playing via
 * [onOpenStation].
 */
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

    // Load the directory once when the browser first appears, then resume the last
    // station played (unless one is already streaming).
    LaunchedEffect(Unit) {
        if (stations.isEmpty()) radio.load()
        radio.resumeLastStation()
    }

    // Single-station providers (KEXP, Classical KING) start playing as soon as
    // they're selected, so open Now Playing the same way a station tap would.
    LaunchedEffect(Unit) {
        radio.autoOpenStation.collect { station -> onOpenStation(station) }
    }

    Column(modifier.fillMaxSize()) {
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
                        stationRows(favStations, favorites, currentStation?.id, radio) { station ->
                            radio.play(station)
                            onOpenStation(station)
                        }
                        sectionHeader("All stations")
                    }
                    stationRows(otherStations, favorites, currentStation?.id, radio) { station ->
                        radio.play(station)
                        onOpenStation(station)
                    }
                }
            }
        }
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

/** Station rows with a trailing favorite (star) toggle. */
private fun LazyListScope.stationRows(
    stations: List<RadioStation>,
    favorites: Set<String>,
    selectedId: String?,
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
