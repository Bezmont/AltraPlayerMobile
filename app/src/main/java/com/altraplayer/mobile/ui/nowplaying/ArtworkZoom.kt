package com.altraplayer.mobile.ui.nowplaying

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.altraplayer.mobile.ui.components.Artwork
import kotlin.math.max
import kotlin.math.min

private const val MAX_SCALE = 6f
/** A pinch must grow the art this much before the zoom view opens. */
private const val OPEN_THRESHOLD = 1.05f
/** Released at or below this scale, the zoom view closes (pinched back out). */
private const val CLOSE_THRESHOLD = 1.02f
/** Longest edge the full-resolution zoom image is decoded at. */
private const val HI_RES_PX = 2048

/**
 * Sticky pinch-zoom of the Now Playing artwork. A pinch on the artwork opens a
 * zoom view over the whole Now Playing area (between the system bars); it stays
 * open after the fingers lift, pans with one finger, and closes when pinched back
 * to normal size, on the X button, or on Back.
 *
 * Geometry is in the viewport's (the Now Playing root's) pixels: the art is a
 * square of side min(width, height) centred in the viewport, scaled by [scale]
 * about the viewport centre and then shifted by [offset].
 */
@Stable
class ArtZoomState {
    var active by mutableStateOf(false)
        private set
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    internal var viewport = IntSize.Zero
    internal var viewportOrigin = Offset.Zero

    fun open() {
        scale = 1f
        offset = Offset.Zero
        active = true
    }

    fun close() {
        active = false
        scale = 1f
        offset = Offset.Zero
    }

    /** Zoom by [zoom] about [centroid] (viewport coordinates), then pan by [pan]. */
    fun transform(zoom: Float, pan: Offset, centroid: Offset) {
        val newScale = (scale * zoom).coerceIn(1f, MAX_SCALE)
        val z = newScale / scale
        val c = Offset(viewport.width / 2f, viewport.height / 2f)
        // Keep the content point under the centroid fixed while scaling.
        val p = if (centroid.isSpecified()) centroid - c else Offset.Zero
        scale = newScale
        offset = clamp(p * (1 - z) + offset * z + pan)
    }

    /** Fingers lifted: a zoom back down to (about) normal size closes the view. */
    fun settle() {
        if (scale <= CLOSE_THRESHOLD) close()
    }

    private fun clamp(o: Offset): Offset {
        val side = min(viewport.width, viewport.height) * scale
        val maxX = max(0f, (side - viewport.width) / 2f)
        val maxY = max(0f, (side - viewport.height) / 2f)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }
}

private fun Offset.isSpecified() = this != Offset.Unspecified

@Composable
fun rememberArtZoomState() = remember { ArtZoomState() }

/** Records the viewport the zoom view will fill. Put it on the Now Playing root. */
fun Modifier.artZoomViewport(state: ArtZoomState): Modifier = onGloballyPositioned {
    state.viewport = it.size
    state.viewportOrigin = it.positionInRoot()
}

/**
 * Lets a two-finger pinch on this element open [state]'s zoom view. The pinch
 * that opens it keeps driving it until the fingers lift (those pointers stay with
 * this element). Two-finger events are consumed on the Initial pass so a
 * surrounding pager or drag/tap detector doesn't also act on them.
 */
fun Modifier.pinchToZoom(state: ArtZoomState, enabled: Boolean): Modifier =
    if (!enabled) this else composed {
        var origin by remember { mutableStateOf(Offset.Zero) }
        this
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(state) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var started = false
                    var cumulative = 1f
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2 || (started && pressed == 1)) {
                            val zoom = event.calculateZoom()
                            if (!started) {
                                cumulative *= zoom
                                if (cumulative > OPEN_THRESHOLD) {
                                    started = true
                                    state.open()
                                }
                            } else {
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val local = if (centroid.isSpecified()) {
                                    centroid + origin - state.viewportOrigin
                                } else {
                                    Offset.Unspecified
                                }
                                state.transform(zoom, event.calculatePan(), local)
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    if (started) state.settle()
                }
            }
    }

/**
 * The open zoom view: fills its parent (put it last in the Now Playing root so
 * it draws over everything), shows [uri] at full resolution, and handles pinch
 * and one-finger pan until closed.
 */
@Composable
fun ArtZoomOverlay(state: ArtZoomState, uri: Uri?) {
    if (!state.active) return
    BackHandler { state.close() }
    val density = LocalDensity.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(state) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        state.transform(
                            event.calculateZoom(),
                            event.calculatePan(),
                            event.calculateCentroid(useCurrent = true),
                        )
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    state.settle()
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = state.scale
                    scaleY = state.scale
                    translationX = state.offset.x
                    translationY = state.offset.y
                },
            contentAlignment = Alignment.Center,
        ) {
            val side = with(density) { min(state.viewport.width, state.viewport.height).toDp() }
            Box(Modifier.size(side)) {
                // Screen-sized copy (normally already cached) shows at once; the
                // full-resolution decode lands on top so deep zoom stays sharp.
                Artwork(uri, Modifier.fillMaxSize(), shape = RectangleShape)
                if (uri != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(uri)
                            .size(HI_RES_PX)
                            .build(),
                        contentDescription = "Album artwork",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        IconButton(
            onClick = { state.close() },
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Black.copy(alpha = 0.55f),
                contentColor = Color.White,
            ),
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "Reset zoom")
        }
    }
}
