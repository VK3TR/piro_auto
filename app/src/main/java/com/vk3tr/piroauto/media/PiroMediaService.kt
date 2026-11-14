package com.vk3tr.piroauto.media

import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.vk3tr.piroauto.PiroAutoApp
import com.vk3tr.piroauto.R
import com.vk3tr.piroauto.protocol.Display
import com.vk3tr.piroauto.protocol.RadioState
import com.vk3tr.piroauto.radio.Connection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The one service behind both screens (docs/phase1-plan.md, "Architecture").
 * Android Auto and the phone's activity are both clients of this session;
 * the PiRO connection itself lives in [com.vk3tr.piroauto.radio.RadioController].
 *
 * Test build: every command from every controller is logged with the
 * package that sent it (spike S2). Custom buttons: "Rate" cycles the
 * console knob's tune rate, and "Mark" puts a note in the log.
 */
@OptIn(UnstableApi::class)
class PiroMediaService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as PiroAutoApp
    private var marks = 0

    override fun onCreate() {
        super.onCreate()
        val radio = app.radio
        val player = RadioPlayer(Looper.getMainLooper(), radio.knob.durationMs, { radio.knob.positionMs }, object : RadioPlayer.Actions {
            override fun onPlayWhenReady(playWhenReady: Boolean) = radio.onPlayPause(playWhenReady)
            override fun onSkip(steps: Int, command: String) = radio.step(steps, command)
            override fun onSeek(positionMs: Long, command: String) = radio.progressBarSeek(positionMs, command)
        })
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setCustomLayout(buttons(radio.tuneRate.value))
            .build()

        scope.launch {
            radio.tuneRate.collect { rate -> session?.setCustomLayout(buttons(rate)) }
        }

        scope.launch {
            combine(radio.state, radio.connection, radio.ptt.state) { s, c, _ -> nowPlaying(s, c) }
                .collect { (title, subtitle) -> player.setNowPlaying(title, subtitle) }
        }
        app.log.add("service", "Media service created")
    }

    /** The player's custom buttons: the knob's tune rate (its label shows the rate) and Mark. */
    private fun buttons(rate: Display.TuneRate): ImmutableList<CommandButton> = ImmutableList.of(
        CommandButton.Builder()
            .setDisplayName(getString(R.string.rate, rate.label))
            .setIconResId(R.drawable.ic_rate)
            .setSessionCommand(RATE)
            .build(),
        CommandButton.Builder()
            .setDisplayName(getString(R.string.mark))
            .setIconResId(R.drawable.ic_mark)
            .setSessionCommand(MARK)
            .build(),
    )

    private fun nowPlaying(s: RadioState, c: Connection): Pair<String, String?> = when (c) {
        is Connection.Connected -> app.radio.ptt.describe()?.let { it to Display.title(s) } ?: run {
            val meter = s.smeterRaw?.let { Display.smeter(it) }
            val flags = listOfNotNull(
                "ON AIR (another client)".takeIf { s.transmitting },
                s.lanControlClient?.let { "Paused: $it has the radio" },
                "Digital mode in use".takeIf { s.activeAppModes.isNotEmpty() },
            )
            val subtitle = (listOfNotNull(meter) + flags + listOfNotNull(s.decodedText.takeLast(40).trim().ifEmpty { null }))
                .joinToString(" · ")
            Display.title(s) to subtitle.ifEmpty { null }
        }
        is Connection.Connecting -> "Connecting..." to null
        is Connection.Retrying -> "Reconnecting in ${c.inSeconds} s" to c.reason
        Connection.Idle -> getString(R.string.not_connected) to "Set the PiRO address on the phone"
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        app.log.add("service", "Media service destroyed")
        super.onDestroy()
    }

    private fun who(controller: MediaSession.ControllerInfo) = controller.packageName

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            app.log.add("controller", "Connected: ${who(controller)} (uid ${controller.uid})")
            return MediaSession.ConnectionResult.accept(
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(MARK).add(RATE).build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            app.log.add("controller", "Disconnected: ${who(controller)}")
        }

        @Deprecated("Logged for spike S2; still called by Media3 1.5")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            app.log.add("command", "${RadioPlayer.commandName(playerCommand)} from ${who(controller)}")
            app.radio.lastCommandFrom = who(controller)
            return SessionResult.RESULT_SUCCESS
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                MARK.customAction -> {
                    marks++
                    app.log.add("mark", "Mark $marks from ${who(controller)}")
                }
                RATE.customAction -> app.radio.cycleTuneRate("Rate button from ${who(controller)}")
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(BrowseTree.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Futures.immediateFuture(
                LibraryResult.ofItemList(BrowseTree.children(this@PiroMediaService, parentId), params),
            )
    }

    private companion object {
        val MARK = SessionCommand("com.vk3tr.piroauto.MARK", Bundle.EMPTY)
        val RATE = SessionCommand("com.vk3tr.piroauto.RATE", Bundle.EMPTY)
    }
}
