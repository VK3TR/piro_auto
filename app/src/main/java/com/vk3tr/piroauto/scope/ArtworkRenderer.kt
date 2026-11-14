package com.vk3tr.piroauto.scope

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.protocol.RadioState
import java.io.ByteArrayOutputStream

/**
 * Draws a square spectrum snapshot for Android Auto's now-playing artwork
 * (an experiment: whether Android Auto keeps refreshing artwork this often
 * is what the car test finds out).
 *
 * Layout, top to bottom: frequency and mode, the spectrum trace with the
 * dial marker, and the most recent [WATERFALL_ROWS] waterfall lines. 320 px
 * square, JPEG, a few tens of kilobytes. Not thread-safe: one renderer per
 * caller.
 */
class ArtworkRenderer(private val size: Int = 320) {
    private var pixels = IntArray(0)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = size * 0.085f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(124, 252, 154)
        style = Paint.Style.STROKE
        strokeWidth = size / 160f
    }
    private val dialPaint = Paint().apply {
        color = Color.rgb(255, 80, 80)
        strokeWidth = size / 160f
    }
    private val gridPaint = Paint().apply { color = Color.argb(60, 255, 255, 255) }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** The JPEG bytes, or null if there is no scope data yet. */
    fun render(model: ScopeModel, state: RadioState): ByteArray? {
        val line = model.latest ?: return null
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val headerH = size * 0.15f
        val traceTop = headerH
        val traceH = size * 0.32f
        val waterfallTop = traceTop + traceH

        // Frequency and mode
        canvas.drawText(Display.title(state), size * 0.04f, headerH * 0.72f, textPaint)

        // Waterfall: the newest rows, stretched to the lower part
        val (w, px) = model.copyWaterfall(pixels)
        pixels = px
        if (w > 0) {
            val rows = minOf(WATERFALL_ROWS, ScopeModel.ROWS)
            val src = Bitmap.createBitmap(w, rows, Bitmap.Config.ARGB_8888)
            src.setPixels(px, 0, w, 0, 0, w, rows)
            canvas.drawBitmap(src, null, Rect(0, waterfallTop.toInt(), size, size), bitmapPaint)
            src.recycle()
        }

        // Spectrum trace
        for (i in 1..3) {
            val y = traceTop + traceH * i / 4
            canvas.drawLine(0f, y, size.toFloat(), y, gridPaint)
        }
        val n = line.points.size
        if (n > 1) {
            val path = Path()
            for (i in 0 until n) {
                val x = i * size.toFloat() / (n - 1)
                val y = traceTop + traceH - ScopeModel.level(line.points[i]) / 255f * traceH
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, tracePaint)
        }

        // Dial marker
        val span = (line.highHz - line.lowHz).toFloat()
        val dial = state.frequencyHz
        if (dial != null && span > 0) {
            val x = (dial - line.lowHz) / span * size
            canvas.drawLine(x, traceTop, x, size.toFloat(), dialPaint)
        }

        val out = ByteArrayOutputStream(32 * 1024)
        bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private companion object {
        const val WATERFALL_ROWS = 80
        const val JPEG_QUALITY = 85
    }
}
