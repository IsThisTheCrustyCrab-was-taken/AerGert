package de.seemoo.at_tracking_detection.ui.badapple

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Draws one Bad Apple frame as a grid of the map's own location pins, anchored to real coordinates
 * so the "display" pans and zooms with the map like the tracker markers it borrows its look from.
 *
 * The grid's top-left corner is [northWest]; its size is [widthPx] x [heightPx] screen pixels at
 * zoom level [zoom]. Web Mercator pixel space doubles with every zoom level, so the size at any
 * other zoom follows from that without projecting a second corner (which could land on another copy
 * of the wrapped world).
 */
class BadAppleOverlay(
    private val frames: BadAppleFrames,
    private val northWest: GeoPoint,
    private val widthPx: Float,
    private val heightPx: Float,
    private val zoom: Double,
    private val pin: Drawable,
) : Overlay() {

    /** Frame to draw; -1 draws nothing. */
    var frame: Int = -1

    private val topLeft = Point()
    private val clip = Rect()
    private val cell = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var glyph: Bitmap? = null

    private var drawCount = 0
    private var drawNanosTotal = 0L
    private var drawNanosMax = 0L

    /** Time spent recording this overlay's draw calls (UI thread side), for the playback log. */
    val averageDrawMillis: Double get() = if (drawCount == 0) 0.0 else drawNanosTotal / 1e6 / drawCount
    val maxDrawMillis: Double get() = drawNanosMax / 1e6

    /** Rasterizes the pin ahead of the first draw, so playback does not start with a slow frame. */
    fun prepare() {
        if (glyph == null) glyph = rasterizePin(heightPx / frames.height)
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val current = frame
        if (current < 0) return
        val start = System.nanoTime()
        drawFrame(canvas, projection, current)
        val elapsed = System.nanoTime() - start
        drawCount++
        drawNanosTotal += elapsed
        if (elapsed > drawNanosMax) drawNanosMax = elapsed
    }

    private fun drawFrame(canvas: Canvas, projection: Projection, current: Int) {
        projection.toPixels(northWest, topLeft)
        val scale = 2.0.pow(projection.zoomLevel - zoom).toFloat()
        val cellWidth = widthPx * scale / frames.width
        val cellHeight = heightPx * scale / frames.height
        if (!(cellWidth > 0f && cellHeight > 0f)) return
        val glyph = glyph ?: rasterizePin(cellHeight).also { glyph = it }

        // Only the cells that intersect the visible area are drawn.
        if (!canvas.getClipBounds(clip)) return
        val left = topLeft.x.toFloat()
        val top = topLeft.y.toFloat()
        val firstX = floor((clip.left - left) / cellWidth).toInt().coerceIn(0, frames.width)
        val lastX = ceil((clip.right - left) / cellWidth).toInt().coerceIn(0, frames.width)
        val firstY = floor((clip.top - top) / cellHeight).toInt().coerceIn(0, frames.height)
        val lastY = ceil((clip.bottom - top) / cellHeight).toInt().coerceIn(0, frames.height)
        if (firstX >= lastX || firstY >= lastY) return

        // The pin keeps its proportions and is centred in its cell.
        val pinHeight = cellHeight * PIN_HEIGHT_IN_CELLS
        val pinWidth = pinHeight * glyph.width / glyph.height
        val insetX = (cellWidth - pinWidth) / 2f
        val insetY = (cellHeight - pinHeight) / 2f
        for (y in firstY until lastY) {
            for (x in firstX until lastX) {
                if (!frames.isDark(current, x, y)) continue
                cell.left = left + x * cellWidth + insetX
                cell.top = top + y * cellHeight + insetY
                cell.right = cell.left + pinWidth
                cell.bottom = cell.top + pinHeight
                canvas.drawBitmap(glyph, null, cell, paint)
            }
        }
    }

    /**
     * The pin, rasterized once (zooming only scales it). The pin's path spans x 5..19 and y 2..22
     * of its 24-unit viewport, so the bitmap is cropped to that and the pin fills it.
     */
    private fun rasterizePin(cellHeight: Float): Bitmap {
        val height = (cellHeight * PIN_HEIGHT_IN_CELLS * GLYPH_OVERSAMPLING)
            .roundToInt().coerceIn(MIN_GLYPH_PX, MAX_GLYPH_PX)
        val unit = height / PIN_PATH_HEIGHT
        val bitmap = createBitmap(ceil(PIN_PATH_WIDTH * unit).toInt().coerceAtLeast(1), height)
        val left = (-PIN_PATH_LEFT * unit).roundToInt()
        val top = (-PIN_PATH_TOP * unit).roundToInt()
        val size = (VIEWPORT * unit).roundToInt()
        pin.setBounds(left, top, left + size, top + size)
        pin.draw(Canvas(bitmap))
        return bitmap
    }

    override fun onDetach(mapView: MapView?) {
        // Not recycled: a display list still in flight may reference it.
        glyph = null
    }

    private companion object {
        const val VIEWPORT = 24f
        const val PIN_PATH_LEFT = 5f
        const val PIN_PATH_TOP = 2f
        const val PIN_PATH_WIDTH = 14f
        const val PIN_PATH_HEIGHT = 20f
        /** Pins slightly taller than their cell overlap their neighbours, so filled areas read as solid. */
        const val PIN_HEIGHT_IN_CELLS = 1.15f
        /** Rasterized at twice the starting size so zooming in a little stays sharp. */
        const val GLYPH_OVERSAMPLING = 2f
        const val MIN_GLYPH_PX = 8
        const val MAX_GLYPH_PX = 128
    }
}
