package com.altraplayer.mobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.net.Uri
import com.altraplayer.mobile.data.model.Song

/**
 * Compact playback bar shown above the bottom navigation whenever something is
 * loaded. Tap opens the full Now Playing screen — or, while a [radio] station is
 * streaming, that station's screen. Radio takes priority over [song] since the
 * two share one player and a live stream has no library [Song].
 *
 * [onSwitchToRadio] / [onReturnToLocalQueue] hop between the two modes; pass null
 * for whichever isn't available (nothing to resume / no preserved queue) and its
 * button is omitted. [onStopRadio] is likewise null when no station is streaming. The title/subtitle shrink to fit whatever buttons show.
 */
@Composable
fun MiniPlayer(
    song: Song?,
    isPlaying: Boolean,
    progress: Float,
    onClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
    radio: RadioDisplay? = null,
    onSwitchToRadio: (() -> Unit)? = null,
    onReturnToLocalQueue: (() -> Unit)? = null,
    onStopRadio: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = song != null || radio != null,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        // Resolve what to show: a radio stream (no Song) wins over library audio.
        val artworkUri: Uri? = radio?.artworkUri ?: song?.artworkUri
        val title: String = radio?.title ?: song?.title ?: return@AnimatedVisibility
        val subtitle: String = radio?.subtitle ?: song?.artist ?: ""
        val isRadio = radio != null
        Surface(
            tonalElevation = 3.dp,
            shadowElevation = 12.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = modifier.fillMaxWidth(),
        ) {
            // Keep the surface full-bleed so its color tints the gesture-nav area,
            // but pad the interactive content clear of the system navigation bar.
            Column(modifier = Modifier.navigationBarsPadding()) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onClick)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(artworkUri, modifier = Modifier.size(44.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                        )
                    }
                    // A live radio stream has no "next" or play queue — hide both.
                    if (!isRadio) {
                        IconButton(onClick = onNext) {
                            Icon(Icons.Filled.SkipNext, contentDescription = "Next")
                        }
                        IconButton(onClick = onOpenQueue) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Play queue")
                        }
                        onSwitchToRadio?.let { switch ->
                            IconButton(onClick = switch) {
                                Icon(Icons.Filled.Radio, contentDescription = "Radio")
                            }
                        }
                    } else {
                        onStopRadio?.let { stop ->
                            IconButton(onClick = stop) {
                                Icon(Icons.Filled.Stop, contentDescription = "Stop")
                            }
                        }
                        onReturnToLocalQueue?.let { back ->
                            IconButton(onClick = back) {
                                Icon(Icons.Filled.LibraryMusic, contentDescription = "Local queue")
                            }
                        }
                    }
                }
                // Radio streams are live (indeterminate length); no progress bar.
                if (!isRadio) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** What the mini player shows while a radio station is streaming (no [Song]). */
data class RadioDisplay(
    val title: String,
    val subtitle: String,
    val artworkUri: Uri?,
)
