package com.vk3tr.piroauto.protocol

/**
 * The rules that decide what may key the radio (docs/phase1-plan.md, "PTT
 * design and safety" and "PTT on a media key"). Pure functions, so they are
 * unit-tested; the app's PttController only carries them out.
 */
object PttRules {
    /** Android Auto's own app: the car's keys and on-screen buttons. */
    const val ANDROID_AUTO = "com.google.android.projection.gearhead"

    /** Over limit when the server has no PTT lease (PiRO v145/v146): shorter, because a lost link can leave the radio keyed 15-30 s more. */
    const val OVER_LIMIT_NO_LEASE_S = 30

    /** Warning tone this many seconds before the over limit. */
    const val WARNING_BEFORE_S = 10

    /** Presses closer together than this are key bounce. */
    const val DEBOUNCE_MS = 300L

    enum class Action { KEY, UNKEY, MUTE, UNMUTE, IGNORE }

    data class Decision(val action: Action, val reason: String)

    /**
     * What a play or pause command from the player should do.
     *
     * @param pause true for pause (the car's play/pause key while playing), false for play
     * @param fromPackage the app that sent the command
     * @param ownPackage this app's package (its phone screen and notification)
     * @param pttEnabled PTT turned on in settings
     * @param keyed this app is keying (or trying to key) the radio
     * @param msSinceLastToggle time since the last accepted PTT press
     */
    fun onPlayPause(
        pause: Boolean,
        fromPackage: String?,
        ownPackage: String,
        pttEnabled: Boolean,
        keyed: Boolean,
        msSinceLastToggle: Long,
    ): Decision {
        val carPress = fromPackage == ANDROID_AUTO || fromPackage == ownPackage
        if (keyed) {
            // A bounce of the press that just keyed must not unkey; anything else does, at once.
            if (carPress && msSinceLastToggle < DEBOUNCE_MS) return Decision(Action.IGNORE, "second press within $DEBOUNCE_MS ms (key bounce)")
            return Decision(Action.UNKEY, "${if (pause) "pause" else "play"} from ${fromPackage ?: "unknown"} while transmitting")
        }
        if (!pttEnabled) return if (pause) Decision(Action.MUTE, "pause") else Decision(Action.UNMUTE, "play")
        if (!pause) return Decision(Action.IGNORE, "play never keys")
        if (!carPress) {
            return Decision(Action.IGNORE, "pause from ${fromPackage ?: "unknown"} can't key the radio")
        }
        if (msSinceLastToggle < DEBOUNCE_MS) return Decision(Action.IGNORE, "second press within $DEBOUNCE_MS ms (key bounce)")
        return Decision(Action.KEY, "pause from $fromPackage")
    }

    /** Why PTT can't key now, or null if it can. */
    fun refusal(
        state: RadioState,
        connected: Boolean,
        pttEnabled: Boolean,
        callsign: String,
        acknowledged: Boolean,
        micPermission: Boolean,
    ): String? = when {
        !pttEnabled -> "PTT is turned off in settings"
        callsign.isBlank() || !acknowledged -> "PTT needs your callsign and the acknowledgement in settings"
        !connected -> "not connected to PiRO"
        !micPermission -> "no microphone permission"
        state.lanControlClient != null -> "${state.lanControlClient} has the radio over the LAN"
        state.transmitting -> "the radio is already transmitting (another client)"
        state.activeAppModes.isNotEmpty() -> "a digital mode is in use (${state.activeAppModes.joinToString()})"
        "adpcm" !in state.audioCodecs -> "PiRO doesn't accept compressed microphone audio"
        else -> null
    }

    /** Seconds left in an over that started [elapsedS] ago, given the limit. */
    fun secondsLeft(elapsedS: Int, limitS: Int = OVER_LIMIT_NO_LEASE_S): Int = (limitS - elapsedS).coerceAtLeast(0)
}
