package io.github.lejw0925.virtualscreen.ui

import android.graphics.Bitmap
import android.graphics.Color
import io.github.lejw0925.virtualscreen.backend.VirtualScreenViewport

/** Sample only the existing preview under the left/right system icons. Never request another frame. */
internal fun viewerDarkIcons(frame: Bitmap?, width: Int, height: Int, barHeight: Int): Boolean {
    if (frame == null || frame.isRecycled || frame.config == Bitmap.Config.HARDWARE || barHeight <= 0) return false
    val viewport = VirtualScreenViewport.fit(width,height,frame.width,frame.height) ?: return false
    val strip = barHeight.coerceAtMost(height)
    var light = 0
    for (y in 1..3) for (x in 0 until 10) {
        // Skip the center cutout. Outside the fitted frame the viewer is black.
        val column = if (x < 5) x else x + 4
        val p = viewport.toDisplay(width * (column + .5f) / 14f, strip * y / 4f) ?: continue
        if (Color.luminance(frame.getPixel(p.x,p.y)) > .18f) light++
    }
    return light > 15
}
