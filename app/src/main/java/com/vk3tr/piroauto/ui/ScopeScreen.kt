package com.vk3tr.piroauto.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.protocol.RadioState
import com.vk3tr.piroauto.radio.RadioController
import com.vk3tr.piroauto.scope.ScopeModel

private val SPANS = listOf(2_500L, 5_000L, 10_000L, 25_000L, 50_000L, 100_000L, 250_000L, 500_000L)

/** Pixels and bitmap reused between frames. */
private class WaterfallBuffer {
    var pixels = IntArray(0)
    var bitmap: Bitmap? = null
}

/**
 * The full-screen RF waterfall (docs/phase1-plan.md, "Phone screen"): the
 * radio's own scope as a spectrum trace and a scrolling waterfall. Tap a
 * signal to tune to it; the span buttons set the radio's scope span.
 * For use when parked or by a passenger.
 */
@Composable
fun ScopeScreen(radio: RadioController) {
    val state by radio.state.collectAsState()
    val version by radio.spectrum.version.collectAsState()
    val buffer = remember { WaterfallBuffer() }
    val line = radio.spectrum.latest

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(Display.title(state), color = Color.White, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Text(state.smeterRaw?.let { Display.smeter(it) } ?: "", color = Color(0xFF7CFC9A), fontSize = 18.sp)
        }
        Text("Swipe right for settings, left for controls · parked or passenger use", color = Color.Gray, fontSize = 11.sp)

        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { tap ->
                            val l = radio.spectrum.latest ?: return@detectTapGestures
                            val hz = l.lowHz + ((tap.x / size.width) * (l.highHz - l.lowHz)).toLong()
                            radio.tuneTo(hz, "scope tap")
                        }
                    },
            ) {
                version // redraw on every new line
                val current = radio.spectrum.latest ?: return@Canvas
                val traceH = size.height * 0.3f

                // Waterfall
                val (w, px) = radio.spectrum.copyWaterfall(buffer.pixels)
                buffer.pixels = px
                if (w > 0) {
                    val bmp = buffer.bitmap?.takeIf { it.width == w } ?: Bitmap.createBitmap(w, ScopeModel.ROWS, Bitmap.Config.ARGB_8888)
                    buffer.bitmap = bmp
                    bmp.setPixels(px, 0, w, 0, 0, w, ScopeModel.ROWS)
                    drawImage(
                        image = bmp.asImageBitmap(),
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(w, ScopeModel.ROWS),
                        dstOffset = IntOffset(0, traceH.toInt()),
                        dstSize = IntSize(size.width.toInt(), (size.height - traceH).toInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }

                // Grid and spectrum trace
                for (i in 1..3) {
                    val y = traceH * i / 4
                    drawLine(Color(0x33FFFFFF), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
                val n = current.points.size
                if (n > 1) {
                    val path = Path()
                    for (i in 0 until n) {
                        val x = i * size.width / (n - 1)
                        val y = traceH - ScopeModel.level(current.points[i]) / 255f * traceH
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, Color(0xFF7CFC9A), style = Stroke(width = 2f))
                }

                // Receive passband and dial marker
                val span = (current.highHz - current.lowHz).toFloat()
                val dial = state.frequencyHz
                if (dial != null && span > 0) {
                    fun xOf(hz: Long) = ((hz - current.lowHz) / span) * size.width
                    passband(state, dial)?.let { (lo, hi) ->
                        drawRect(Color(0x30FFFFFF), topLeft = Offset(xOf(lo), 0f), size = Size(xOf(hi) - xOf(lo), size.height))
                    }
                    val x = xOf(dial)
                    drawLine(Color(0xFFFF5050), Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
                }
                drawLine(Color(0x66FFFFFF), Offset(0f, traceH), Offset(size.width, traceH), strokeWidth = 1f)
            }

            when {
                !state.scopeEnabled -> Message(
                    "PiRO's scope is off. Set CIV_SCOPE_ENABLED=true in /etc/piro/piro.env and restart PiRO.",
                )
                line == null -> Message("Waiting for scope data...")
            }
        }

        // Frequency labels
        if (line != null) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(mhz(line.lowHz), color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(mhz((line.lowHz + line.highHz) / 2), color = Color.LightGray, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                Text(mhz(line.highHz), color = Color.LightGray, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
        }

        // Span
        val currentSpan = line?.let { (it.highHz - it.lowHz) / 2 }
        val index = currentSpan?.let { s -> SPANS.indexOfFirst { it >= s }.takeIf { it >= 0 } ?: SPANS.lastIndex }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            OutlinedButton(
                onClick = { index?.let { if (it > 0) radio.setScopeSpan(SPANS[it - 1]) } },
                enabled = index != null && index > 0 && !state.transmitting,
            ) { Text("Span −") }
            Text(currentSpan?.let { "±${spanText(it)}" } ?: "", color = Color.White, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            OutlinedButton(
                onClick = { index?.let { if (it < SPANS.lastIndex) radio.setScopeSpan(SPANS[it + 1]) } },
                enabled = index != null && index < SPANS.lastIndex && !state.transmitting,
            ) { Text("Span +") }
        }
        Text("Tap a signal to tune to it", color = Color.Gray, fontSize = 11.sp)
    }
}

@Composable
private fun Message(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
    }
}

/** The receive passband around the dial for the mode, roughly as an operator would see it. */
private fun passband(state: RadioState, dial: Long): Pair<Long, Long>? {
    val mode = state.mode ?: return null
    return when {
        mode == "USB" -> dial + 200 to dial + 2_900
        mode == "LSB" -> dial - 2_900 to dial - 200
        mode.startsWith("CW") -> dial - 250 to dial + 250
        mode.startsWith("RTTY") -> dial - 500 to dial + 500
        mode == "AM" -> dial - 4_000 to dial + 4_000
        mode == "FM" -> dial - 7_500 to dial + 7_500
        else -> null
    }
}

private fun mhz(hz: Long): String = "%.4f MHz".format(hz / 1_000_000.0)

private fun spanText(hz: Long): String = if (hz >= 1_000) "${hz / 1_000.0}".removeSuffix(".0") + " kHz" else "$hz Hz"
