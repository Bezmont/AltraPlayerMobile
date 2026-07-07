package com.altraplayer.mobile.ui.nowplaying

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Extracts a pleasing dominant color from album artwork for the Now Playing
 * backdrop, animating smoothly between tracks. Falls back to [fallback].
 */
@Composable
fun rememberDominantColor(uri: Uri?, fallback: Color): Color {
    val context = LocalContext.current
    var target by remember(uri) { mutableStateOf(fallback) }

    androidx.compose.runtime.LaunchedEffect(uri) {
        if (uri == null) {
            target = fallback
            return@LaunchedEffect
        }
        val color = withContext(Dispatchers.IO) {
            val request = ImageRequest.Builder(context)
                .data(uri)
                .allowHardware(false) // Palette needs a software bitmap
                .build()
            val result = context.imageLoader.execute(request)
            val bitmap = (result as? SuccessResult)?.drawable?.let { it as? BitmapDrawable }?.bitmap
            bitmap?.let { extractColor(it) }
        }
        target = color ?: fallback
    }

    val animated: State<Color> = animateColorAsState(targetValue = target, label = "dominantColor")
    return animated.value
}

private fun extractColor(bitmap: Bitmap): Color? {
    val palette = Palette.from(bitmap).clearFilters().generate()
    val swatch = palette.darkVibrantSwatch
        ?: palette.darkMutedSwatch
        ?: palette.vibrantSwatch
        ?: palette.dominantSwatch
        ?: return null
    return Color(swatch.rgb)
}
