package com.vk3tr.piroauto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vk3tr.piroauto.PiroAutoApp
import com.vk3tr.piroauto.protocol.Bands
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.protocol.MicGain
import com.vk3tr.piroauto.protocol.RadioState
import com.vk3tr.piroauto.radio.RadioController
import kotlin.math.roundToInt

private val VOICE_MODES = listOf("LSB", "USB", "AM", "FM", RadioController.FREEDV)

/** A confirmation waiting for the operator: its question and what to do on OK. */
private class Pending(val title: String, val text: String, val action: () -> Unit)

/**
 * The third page: buttons for basic functions, in thirds (bands, modes,
 * functions). Swipe right to go back to the RF waterfall.
 */
@Composable
fun ControlsScreen(app: PiroAutoApp) {
    val radio = app.radio
    val state by radio.state.collectAsState()
    var pending by remember { mutableStateOf<Pending?>(null) }
    var slider by remember { mutableStateOf<String?>(null) } // "mic" or "power"
    val busy = state.transmitting

    /** Runs [action], asking first if another user's digital mode would be disturbed. */
    fun guarded(what: String, action: () -> Unit) {
        if (state.otherAppModes.isEmpty()) action()
        else pending = Pending(
            "Digital mode in use",
            "${state.otherAppModes.joinToString { it.removeSuffix("Active").uppercase() }} is running in PiRO. $what anyway?",
            action,
        )
    }

    Column(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Display.title(state), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Text(state.smeterRaw?.let { Display.smeter(it) } ?: "", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            if (busy) "Transmitting: changes wait until receive" else "Swipe right for the waterfall",
            style = MaterialTheme.typography.bodySmall,
            color = if (busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Section("Band") {
            Grid(Bands.ALL, columns = 4) { band ->
                Toggle(
                    label = band.name,
                    selected = Bands.of(state.frequencyHz) == band,
                    enabled = !busy,
                ) { guarded("Change band") { radio.selectBand(band) } }
            }
        }
        HorizontalDivider()
        Section("Mode") {
            Grid(VOICE_MODES, columns = 3) { mode ->
                Toggle(
                    label = mode,
                    selected = modeSelected(state, mode),
                    enabled = !busy,
                ) { guarded("Change mode") { radio.selectMode(mode) } }
            }
        }
        HorizontalDivider()
        Section("Functions") {
            val functions = listOf("preamp", "nr", "hamnoise", "squelch", "notch", "filter", "tune", "mic", "power")
            Grid(functions, columns = 3) { f ->
                when (f) {
                    "preamp" -> Toggle("Pre-amp\n${listOf("Off", "1", "2").getOrElse(state.preamp ?: 0) { "?" }}", (state.preamp ?: 0) > 0, !busy) { radio.cyclePreamp() }
                    "nr" -> Toggle("NR", state.noiseReduction == true, !busy) { radio.toggleNoiseReduction() }
                    "hamnoise" -> Toggle("HamNoise", state.hamNoise, true) { radio.toggleHamNoise() }
                    "squelch" -> Toggle("Squelch", state.squelchEnabled, true) { radio.toggleSquelch() }
                    "notch" -> Toggle("Notch", state.notch == true, !busy) { radio.toggleNotch() }
                    "filter" -> Toggle("Filter\nFIL${state.filter ?: "?"}", false, !busy) { radio.cycleFilter() }
                    "tune" -> Toggle("Tune", false, !busy) {
                        pending = Pending(
                            "Start the tuner?",
                            "The antenna tuner transmits a carrier for a few seconds. Use a clear frequency.",
                        ) { radio.startTune() }
                    }
                    "mic" -> Toggle("Mic gain\n${signed(app.settings.micGainDb)} dB", false, true) { slider = "mic" }
                    else -> Toggle("TX power\n${state.txPowerW?.let { "$it W" } ?: "?"}", false, !busy) { slider = "power" }
                }
            }
        }
    }

    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(p.title) },
            text = { Text(p.text) },
            confirmButton = { TextButton(onClick = { pending = null; p.action() }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }

    when (slider) {
        "mic" -> SliderDialog(
            title = "Mic gain",
            initial = app.settings.micGainDb.toFloat(),
            range = MicGain.MIN_DB.toFloat()..MicGain.MAX_DB.toFloat(),
            steps = MicGain.MAX_DB - MicGain.MIN_DB - 1,
            format = { "${signed(it.roundToInt())} dB" },
            note = "The app's microphone level, before sending. Lower it if the log reports clipped samples.",
            onDone = { v -> slider = null; v?.let { radio.setMicGain(it.roundToInt()) } },
        )
        "power" -> SliderDialog(
            title = "TX power",
            initial = (state.txPowerW ?: 50).toFloat(),
            range = 5f..100f,
            steps = 18, // 5 W steps
            format = { "${(it / 5).roundToInt() * 5} W" },
            note = "Sets the radio's RF power (scaled to a 100 W maximum).",
            onDone = { v -> slider = null; v?.let { radio.setTxPower((it / 5).roundToInt() * 5) } },
        )
    }
}

private fun modeSelected(state: RadioState, mode: String): Boolean =
    if (mode == RadioController.FREEDV) state.freeDv else !state.freeDv && state.mode == mode && state.dataMode != true

private fun signed(v: Int) = if (v > 0) "+$v" else "$v"

@Composable
private fun ColumnScope.Section(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.padding(top = 4.dp))
        content()
    }
}

/** Lays [items] out in rows of [columns] equal cells, sharing the section's height. */
@Composable
private fun <T> Grid(items: List<T>, columns: Int, cell: @Composable (T) -> Unit) {
    val rows = items.chunked(columns)
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { item -> Column(Modifier.weight(1f).fillMaxHeight()) { cell(item) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A button that is filled when [selected], outlined otherwise. */
@Composable
private fun Toggle(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.fillMaxSize()
    val padding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
    val text: @Composable () -> Unit = { Text(label, textAlign = TextAlign.Center, fontSize = 14.sp, lineHeight = 16.sp, maxLines = 2) }
    if (selected) Button(onClick = onClick, enabled = enabled, modifier = modifier, contentPadding = padding) { text() }
    else OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier, contentPadding = padding) { text() }
}

@Composable
private fun SliderDialog(
    title: String,
    initial: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    format: (Float) -> String,
    note: String,
    onDone: (Float?) -> Unit,
) {
    var value by remember { mutableFloatStateOf(initial.coerceIn(range)) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("$title: ${format(value)}") },
        text = {
            Column {
                Slider(value = value, onValueChange = { value = it }, valueRange = range, steps = steps)
                Text(note, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onDone(value) }) { Text("Set") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}
