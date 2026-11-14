package com.vk3tr.piroauto.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import android.view.WindowManager
import android.app.SearchManager
import android.provider.MediaStore
import com.vk3tr.piroauto.ptt.MicCapture
import com.vk3tr.piroauto.ptt.PttPhase
import com.vk3tr.piroauto.ptt.PttState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.vk3tr.piroauto.PiroAutoApp
import com.vk3tr.piroauto.media.PiroMediaService
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.radio.Connection

/**
 * The phone screen for the test build: server address, connection and
 * radio status, audio statistics, test tuning buttons and the control log.
 * The status view and RF waterfall of phase 1 come later.
 */
class MainActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as PiroAutoApp
        handleVoice(intent)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Pages(app, onShare = ::shareLog, keepScreenOn = ::keepScreenOn)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleVoice(intent)
    }

    /** Assistant on the phone ("play QSY to 7145 on PiRO Auto") can open the app with the words. */
    private fun handleVoice(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(SearchManager.QUERY) ?: return
        (application as PiroAutoApp).radio.voice(query, "Assistant on the phone")
    }

    override fun onStart() {
        super.onStart()
        // Binding a controller starts the media service, which owns playback
        // and its notification, exactly as Android Auto does.
        val token = SessionToken(this, ComponentName(this, PiroMediaService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun shareLog() {
        val app = application as PiroAutoApp
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "PiRO Auto control log")
            putExtra(Intent.EXTRA_TEXT, app.log.export())
        }
        startActivity(Intent.createChooser(send, "Share the control log"))
    }
}

/**
 * Three pages: settings and status; swipe left for the full-screen RF
 * waterfall, and left again for the control buttons. Right goes back. The
 * second and third pages are there only while connected.
 */
@Composable
private fun Pages(app: PiroAutoApp, onShare: () -> Unit, keepScreenOn: (Boolean) -> Unit) {
    val connection by app.radio.connection.collectAsState()
    val connected = connection is Connection.Connected
    val pager = rememberPagerState(pageCount = { 3 })
    LaunchedEffect(connected) { if (!connected && pager.currentPage != 0) pager.animateScrollToPage(0) }
    LaunchedEffect(pager.currentPage) { keepScreenOn(pager.currentPage == 1) }
    HorizontalPager(state = pager, userScrollEnabled = connected, modifier = Modifier.fillMaxSize()) { page ->
        when (page) {
            0 -> TestScreen(app, onShare)
            1 -> ScopeScreen(app.radio)
            else -> ControlsScreen(app)
        }
    }
}

@Composable
private fun TestScreen(app: PiroAutoApp, onShare: () -> Unit) {
    val radio = app.radio
    val state by radio.state.collectAsState()
    val connection by radio.connection.collectAsState()
    val audio by radio.audioStats.collectAsState()
    val muted by radio.muted.collectAsState()
    val rate by radio.tuneRate.collectAsState()
    val lines by app.log.lines.collectAsState()
    val ptt by radio.ptt.state.collectAsState()
    val micTesting by radio.micTesting.collectAsState()
    var url by remember { mutableStateOf(app.settings.serverUrl.ifEmpty { "ws://" }) }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Column(modifier = Modifier.safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("PiRO Auto test build", style = MaterialTheme.typography.titleLarge)
        Text(
            if (connection is Connection.Connected) "Swipe left for the RF waterfall" else "Connect, then swipe left for the RF waterfall",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("PiRO address, e.g. ws://192.168.1.20:8080/") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(onClick = { radio.connect(url) }) { Text("Connect") }
            OutlinedButton(onClick = { radio.disconnect() }) { Text("Disconnect") }
        }

        Spacer(Modifier.height(12.dp))
        Text(connectionText(connection), style = MaterialTheme.typography.bodyMedium)
        if (connection is Connection.Connected) {
            Text(Display.title(state), style = MaterialTheme.typography.headlineSmall)
            val meter = state.smeterRaw?.let { "${Display.smeter(it)} (raw $it)" } ?: "S-meter: -"
            Text("$meter · PiRO build ${state.appVersion ?: "?"} · ${state.clients} client(s)" + if (muted) " · muted" else "")
            if (state.transmitting) Text("The radio is on the air (another client)", color = MaterialTheme.colorScheme.error)
            state.lanControlClient?.let { Text("Paused: $it has the radio", color = MaterialTheme.colorScheme.error) }
            if (state.activeAppModes.isNotEmpty()) Text("Digital mode in use: ${state.activeAppModes.joinToString()}")
            Text(
                "Audio: ${audio.codec} ${if (audio.sampleRate > 0) "${audio.sampleRate} Hz" else ""} · queued ${audio.queuedMs} ms · " +
                    "${audio.packets} packets · ${audio.dropped} dropped · ${audio.gaps} gaps",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Knob: ${rate.label}, ${Display.knobStepHz(state, rate)} Hz a click · click size " +
                    (radio.knob.clickMs?.let { "$it ms" } ?: "not measured yet"),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                OutlinedButton(onClick = { radio.step(-1, "phone button") }) { Text("Step down") }
                OutlinedButton(onClick = { radio.step(+1, "phone button") }) { Text("Step up") }
                OutlinedButton(onClick = { radio.cycleTuneRate("phone button") }) { Text("Rate") }
                OutlinedButton(onClick = { app.log.add("mark", "Mark from the phone") }) { Text("Mark") }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        PttSection(app, connected = connection is Connection.Connected, ptt = ptt, micTesting = micTesting)

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        VoiceSection(app)

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        ArtworkSection(app)

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            Text("Control log", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp))
            OutlinedButton(onClick = onShare) { Text("Share") }
            OutlinedButton(onClick = { app.log.clear() }) { Text("Clear") }
        }
        val listState = rememberLazyListState()
        LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1) }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().height(320.dp)) {
            items(lines) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
    }
}

/**
 * PTT settings and controls. PTT stays off until the operator enters a
 * callsign, ticks the acknowledgement and turns it on.
 */
@Composable
private fun PttSection(app: PiroAutoApp, connected: Boolean, ptt: PttState, micTesting: Boolean) {
    val radio = app.radio
    val settings = app.settings
    var enabled by remember { mutableStateOf(settings.pttEnabled) }
    var callsign by remember { mutableStateOf(settings.callsign) }
    var acknowledged by remember { mutableStateOf(settings.pttAcknowledged) }
    var micSource by remember { mutableStateOf(settings.micSource) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        app.log.add("mic", "Microphone permission ${if (granted) "granted" else "refused"}")
    }
    val canEnable = callsign.isNotBlank() && acknowledged

    Text("Push to talk", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    OutlinedTextField(
        value = callsign,
        onValueChange = {
            callsign = it.uppercase().trim()
            settings.callsign = callsign
            if (callsign.isBlank() && enabled) { enabled = false; settings.pttEnabled = false }
        },
        label = { Text("Your callsign") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = acknowledged, onCheckedChange = {
            acknowledged = it
            settings.pttAcknowledged = it
            if (!it && enabled) { enabled = false; settings.pttEnabled = false }
        })
        Text("I'm licensed to operate this station and responsible for what it transmits", style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = enabled, enabled = canEnable || enabled, onCheckedChange = {
            enabled = it
            settings.pttEnabled = it
            app.log.add("ptt", "PTT ${if (it) "enabled" else "disabled"} on the phone")
            if (it) micPermission.launch(Manifest.permission.RECORD_AUDIO)
        })
        Spacer(Modifier.width(8.dp))
        Text("PTT on: car play/pause and the button below key the radio", style = MaterialTheme.typography.bodySmall)
    }
    Text("Microphone", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    MicCapture.Source.entries.forEach { src ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = micSource == src, onClick = { micSource = src; settings.micSource = src })
            Text(src.label.replaceFirstChar { it.uppercase() })
        }
    }
    OutlinedButton(
        onClick = {
            if (radio.ptt.keyed) return@OutlinedButton
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            radio.micTest()
        },
        enabled = !micTesting && ptt.phase == PttPhase.OFF,
    ) { Text(if (micTesting) "Testing the microphone..." else "Mic test (5 s, doesn't transmit)") }

    val onAir = ptt.phase != PttPhase.OFF
    Button(
        onClick = { radio.pttToggle("phone PTT button") },
        enabled = (enabled && connected) || onAir,
        colors = if (onAir) ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)) else ButtonDefaults.buttonColors(),
        modifier = Modifier.fillMaxWidth().height(72.dp).padding(top = 8.dp),
    ) {
        Text(
            when (ptt.phase) {
                PttPhase.OFF -> "PTT"
                PttPhase.KEYING -> "Keying..."
                PttPhase.ON_AIR -> "TRANSMITTING ${ptt.secondsLeft} s · tap to stop"
                PttPhase.UNKEYING -> "Unkeying..."
            },
            fontSize = 18.sp,
        )
    }
    Text(
        "Tap to transmit, tap again to stop. Each over stops by itself after 30 s. Your PiRO has no PTT time limit of its " +
            "own for lost connections, so if the link drops mid-over the radio can stay keyed for up to 30 s more.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Type a voice command to try the same parser Assistant's words go through. */
@Composable
private fun VoiceSection(app: PiroAutoApp) {
    var text by remember { mutableStateOf("") }
    Text("Voice commands", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Text(
        "In the car: \"Hey Google, play QSY to 7145 on PiRO Auto\". Also: QSY up 5, QSY down 2, " +
            "change to 40 meters, change to LSB. Type one here to try it.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Command") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { app.radio.voice(text, "typed on the phone") }, enabled = text.isNotBlank()) { Text("Try") }
    }
}

/** Experiment: a spectrum snapshot as Android Auto's now-playing artwork. Off by default. */
@Composable
private fun ArtworkSection(app: PiroAutoApp) {
    var interval by remember { mutableIntStateOf(app.settings.artworkIntervalS) }
    Text("Car artwork (experiment)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Text(
        "Shows a spectrum snapshot as the album art in Android Auto, refreshed at the interval chosen. " +
            "It needs PiRO's scope on. Mind the road rules about what a driver may look at.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        listOf(0 to "Off", 2 to "2 s", 5 to "5 s", 10 to "10 s").forEach { (seconds, label) ->
            RadioButton(selected = interval == seconds, onClick = {
                interval = seconds
                app.settings.artworkIntervalS = seconds
                app.log.add("artwork", "Car artwork: ${if (seconds == 0) "off" else "every $seconds s"}")
            })
            Text(label, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

private fun connectionText(c: Connection): String = when (c) {
    Connection.Idle -> "Not connected"
    is Connection.Connecting -> "Connecting to ${c.url}..."
    is Connection.Connected -> "Connected to ${c.url}"
    is Connection.Retrying -> "Lost (${c.reason}); retrying in ${c.inSeconds} s"
}
