# PiRO Android Auto client: Phase 1 plan

As of 2026-11-13. Companion document: [PiRO client protocol specification](protocol-spec.md).

## Summary

Phase 1 delivers a native Android app that presents a PiRO station in Android Auto as a media source: listen to the receiver, tune and change mode from the steering wheel or screen, read decoded text, and key PTT from a car control with a hard transmit time limit. Target: a working sideloaded build in about 14 weeks for one developer.

Key decisions:

- **Android Auto category: media.** It is the only category with audio playback and steering-wheel buttons. The car display shows no scope or waterfall (only navigation apps can draw there).
- **The phone is a second screen.** The same app shows a fuller radio view on the phone while Android Auto runs, including an RF waterfall from the radio's own scope, for parked or passenger use (see [Phone screen](#phone-screen)).
- **PTT is in scope,** as a toggle with a short client time limit and a server-side lease, because Android Auto delivers steering-wheel presses as single key events, not press-and-hold.
- **The client is built from the protocol spec** and is closed-source-ready: it shares no code with PiRO and uses only permissively licensed libraries. All client work lives in the VK3TR/piro_auto repository. The PiRO repository is read-only for this project: the four proposed server changes go into PiRO under AGPL-3.0 only with permission granted for each one, so the client must work fully against an unmodified PiRO.
- **Distribution starts with sideloading.** Play Store review of a media app with a transmit control is uncertain, so it is a later decision, not a phase 1 dependency.

## Scope

| Area | In phase 1 | Out of phase 1 |
| --- | --- | --- |
| Receive | RX audio (Opus, ADPCM fallback), frequency, mode, S-meter text | Raw PCM; scope and waterfall in the car |
| Tuning | Band list, saved frequencies, step up and down, progress-bar tuning with the console knob, voice "tune to 7.150 LSB" | VFO knob on the car display |
| Radio settings | Mode, filter, NR, preamp, HamNoise, voice squelch, TX power preset | RF gain slider, notch, tuner |
| Transmit | Voice PTT from a car control or the screen, mic audio as Opus | CW keying, digital-mode TX (FT8, SSTV, VARA and the rest) |
| Text | Speech-to-text and CW decoder text in the now-playing subtitle | FT8, JS8, VARA and other decode lists |
| Phone screen | Settings, connection status, a live status view (frequency, mode, S-meter, TX state, decoded text) with a large PTT button, and an RF waterfall with tap and drag to tune, for parked or passenger use | Audio-passband waterfall; any scope or waterfall on the car display |
| Server | Four extensions from the protocol spec, each subject to permission: token, PTT lease, protocol version, stream selection with a scope rate cap | Shared saved-frequency list |
| Distribution | Sideload, Play internal testing | Public Play listing |

PiRO's web app keeps working alongside the Android client: both are clients of the same server and share its state.

## Architecture

The client is one Kotlin app on the phone; Android Auto projects its media player to the car, and the app reaches PiRO over a VPN like any browser would.

```mermaid
flowchart TB
  subgraph car["Car: Android Auto head unit"]
    screen["Screen: media player"]
    keys["Steering-wheel keys and console knob"]
    audio["Microphone and speakers"]
  end
  subgraph phone["Android phone"]
    aa["Android Auto"]
    app["Client app (closed source)<br/>Media session: now playing, browse list, car keys<br/>PTT controller: toggle, 60 s limit, server lease<br/>Audio: Opus decode for receive, Opus encode for mic<br/>Link: WebSocket, token, reconnect, version check<br/>Phone screen: live status view, PTT button, RF waterfall, settings"]
    vpn["VPN: WireGuard or Tailscale"]
  end
  subgraph pi["Raspberry Pi"]
    server["PiRO server (AGPL-3.0)<br/>Web app keeps working"]
  end
  radio["Icom transceiver"]
  car <-->|"Android Auto projection over USB or Wi-Fi"| aa
  aa --- app
  app --- vpn
  vpn <-->|"WebSocket over the VPN: JSON control, Opus audio and scope lines"| server
  server <-->|"USB: CI-V control and audio"| radio
```

The app and PiRO share nothing but the protocol, which is what keeps the client outside the AGPL (see [Licensing](#licensing)).

- **Platform:** Kotlin, Android 10 or later, AndroidX Media3 `MediaLibraryService` and `MediaSession`; Android Auto finds it as a media app.
- **One service, two screens:** the connection, audio and PTT live in the media service. The car display (through Android Auto) and the phone's own activity are both views of it, so they always agree and either can key PTT.
- **Player:** a Media3 `SimpleBasePlayer` that plays decoded audio through `AudioTrack`, so play/pause, next/previous, seeks and custom actions all come through one place.
- **Receive audio:** `setAudioCodec {codec: 'opus'}`, 20 ms Opus packets at 16 kHz, decoded by MediaCodec with a synthesised OpusHead, about 200 ms jitter buffer. ADPCM (standard WAV IMA ADPCM blocks) is the fallback.
- **Transmit audio:** `AudioRecord` at 16 kHz mono, MediaCodec Opus encoder, tagged binary frames. PiRO plays any mic audio it receives, so frames are sent only between the `setPtt` on result and `setPtt` off.
- **State:** one repository built from the `connected` snapshot and events. The server and radio are the source of truth. Filter, preamp, NR and TX power aren't broadcast, so they are polled every 2 s, and the S-meter every 500 ms.
- **Connection:** OkHttp WebSocket with the token, no `Origin` header, reconnect with backoff; after connecting it sends `hello`, `setStreams` (scope off unless the phone's RF waterfall is open) and `setAudioCodec`. Against a server without the extensions it runs in compatibility mode.
- **Testing:** Google's Desktop Head Unit, a fake PiRO server written from the spec for automated tests, and a real Pi and IC-7300 into a dummy load.

## In-car UX

The car screen is Android Auto's standard media player; everything the app shows fits its fields and buttons.

**Now playing**

- Title: frequency and mode, for example "7.150.000 LSB". Shows "TRANSMITTING" and the seconds left while keyed.
- Subtitle: S-meter reading, then the latest speech-to-text or CW decoder line, trimmed to one line.
- Artwork: a bitmap the app draws: band, mode, a simple S-meter bar, and a red TX banner while keyed. Redrawn at most once a second.
- Custom buttons (Android Auto shows a few, the rest in an overflow): PTT, Mode, Filter, NR or HamNoise, Squelch, Tune rate. The progress bar tunes: turn the console knob with it selected, or drag it.

**Browse list** (two levels, short lists)

- Bands: one entry per amateur band the radio covers; tapping tunes to the band's last-used or default frequency and mode.
- Saved frequencies: set up on the phone screen (for example repeaters, nets, the club frequency).
- Recent: the last ten frequencies.
- Tune: step entries from −5 kHz to +5 kHz, for tuning with the console knob.

**Car controls.** Steering-wheel keys, console knobs and touchpads, voice and an optional Bluetooth PTT button are covered in [Console and steering-wheel controls](#console-and-steering-wheel-controls).

## Console and steering-wheel controls

Android Auto passes the car's media keys to the app as player commands, and lets the console knob or touchpad move around the app's on-screen buttons and lists. The app maps those to tuning, settings and PTT. It never sees knob turns (except as seeks on the progress bar), key releases, or the volume and voice buttons themselves.

**What each control gives the app**

| Car control | What Android Auto delivers | App action (default) | Settings |
| --- | --- | --- | --- |
| Steering-wheel or console next / previous | Skip to next / previous | Tune up / down one step | Step of 100 Hz, 1 kHz or 5 kHz, or next / previous saved frequency |
| Steering-wheel or console play/pause | Play or pause | PTT toggle when PTT is enabled; mute toggle when not | Single or double press to key |
| Long press of next / previous (some cars) | Seek forward / back, if the car sends it | Tune up / down ten steps | None; spike S2 records which cars send it |
| Console rotary knob, joystick or touchpad | Moves the highlight between on-screen buttons and list items; pressing activates; on the progress bar, turning sends seeks | Choose PTT, Mode, Filter, NR or Squelch; scroll and pick from the Bands, Saved and Tune lists. With the progress bar selected, turning tunes (see below) | None |
| Touchscreen | Taps on buttons and list items | Same as the knob | None |
| Volume knob or wheel volume keys | The car's media volume | Receive volume; the app isn't involved | None |
| Voice button | Starts Google Assistant, which sends the app search or skip commands | "Play 7.150 LSB on &lt;app&gt;", "Play 40 metres on &lt;app&gt;", "Next" | Saved-frequency names are searchable |
| Phone and hang-up keys | Handled by the phone app | A call unkeys the radio and lowers receive audio | None |
| Bluetooth PTT button (accessory) | Press and release, straight to the phone, outside Android Auto | Hold to talk, release to unkey | Paired from the phone screen |

**Tuning with the console knob: the progress bar.** Android Auto handles the knob itself, so turning it normally only moves the highlight. The exception is a media player's progress bar: with the bar selected, turning the knob scrubs through the track and Android Auto sends the app a seek to the new position, as YouTube Music shows. The app presents receiving as a track and turns each seek into a frequency change:

1. The player reports a track with a fixed length and allows seeking, so Android Auto shows a progress bar. A live stream with no length would show no bar.
2. Each millisecond of track position stands for a set number of hertz, and the position rests in the middle of the track.
3. A seek arrives with a new position. The app takes the difference from the middle, converts it to hertz, and tunes by that amount with `setFrequency` (at most 10 requests a second, sending the latest; see the spec's Fast tuning rules).
4. It then reports the position back in the middle, so the next turn is measured from there and the knob has no end stops.
5. Playback speed is reported as zero, so the bar doesn't creep forward by itself while receiving.

**Scale.** The app sets the hertz per millisecond so one click of the knob is one tuning step: 100 Hz in SSB and AM, 10 Hz in CW and data, 5 kHz in FM. A Tune rate button on the player cycles fine, normal and fast (ten times the step). The size of a click in milliseconds is measured per car in spike S2 and stored per car.

**Display.** Android Auto labels the bar with times, such as 2:30 of 5:00, and the app can't change them; the title line shows the real frequency. Dragging the bar on a touchscreen tunes the same way.

**First car results** (one car, PiRO build 146):

- Every command came from Android Auto's own app (`com.google.android.projection.gearhead`): play/pause, next and previous from both the screen and the steering wheel, and progress-bar seeks.
- Each click of the console knob on the progress bar sends one seek, at once. A click moved the bar 12 s on a 600 s track (2%).
- Android Auto counts each seek from its own idea of the bar's position, which follows the last seek; when the app reported the middle, the bar jumped back there on the next screen update. So the app now reports the position the last seek set, and goes back to the middle only near an end.
- No play, pause or audio focus change arrived unprompted while connecting, tuning and muting.
- Near an end of the bar, Android Auto doesn't take the position the app reports until the knob has been still for a moment, and its seeks stick at 0 or the full length at the very end. Counting from the reported middle there turned one click into 30, so the app now measures each seek from whichever is nearer: its reported position or Android Auto's last seek. The track is 6 h long so the ends are rarely reached, and no seek tunes more than 10 clicks.
- The Bluetooth hands-free link (a Mazda) was selected for the microphone, but Android still recorded from the phone's: the link takes about a second to come up. The app now waits for it before using the audio.

**What spike S2 must answer**

| Question | Why it matters | If the answer is bad |
| --- | --- | --- |
| Does each click send a seek at once, or only when the knob stops or is pressed? | Live tuning versus turn, then wait | Still usable as a coarse tuner with larger steps |
| Is a click a fixed time (for example 10 s) or a share of the track length? | How the scale is worked out | Either can be calibrated; the app adjusts the track length |
| Can the position be moved back to the middle without flicker or lost clicks? | Endless turning | Use a long track around the frequency and re-centre only near the ends |
| Does a playing track at speed zero display correctly? | A bar that stays put | Report each position update as it happens |
| Does it behave the same on wired and wireless Android Auto, and across head units? | Which cars get knob tuning | Fall back to the wheel keys and Tune list on cars where it doesn't |

Using the progress bar for something other than playback position may draw comment in a Play review; it doesn't affect sideloaded builds.

**Other ways to tune**

| Option | How it tunes | Status |
| --- | --- | --- |
| Progress bar with the console knob | As above | Phase 1, preferred, subject to S2 |
| Steering-wheel next / previous | One step per press; long press ten steps on cars that send it | Phase 1 |
| Tune list on the car display | Highlight a step from −5 kHz to +5 kHz, press to tune | Phase 1, for cars where the progress bar fails |
| Drag on the phone's RF waterfall | Drag sideways like turning a knob | Phase 1, parked or passenger only |
| Bluetooth media knob set to send next / previous | One step per click, through the same route as the wheel keys | Phase 1 setting |
| Purpose-built Bluetooth knob with PTT | A rotary encoder and PTT button reporting turns, press and release over Bluetooth LE | Candidate accessory, for true hold-to-talk and for cars where the progress bar fails |

**PTT on a media key.** A media key sends one command per press and no release, so PTT is a toggle. Android Auto and the phone also send play and pause by themselves: resuming playback when the car starts, pausing when Bluetooth audio drops or a call comes in. So a command may key the radio only when it is clearly a deliberate press:

1. The app reports "playing" whenever it is receiving, so a press arrives as a pause. A play command never keys.
2. Only a pause from the head unit's keys or on-screen button (Android Auto's own controller, identified by its package) or from the phone's media-button route may key. Pauses from Google Assistant, other apps or the system can only unkey.
3. PTT must be enabled in settings, and the radio free: connected, no app mode, LAN takeover or other client transmitting.
4. A second press within 300 ms is treated as key bounce and ignored, unless double-press mode is on.
5. While transmitting, any command from any source unkeys.

In double-press mode, two presses within 600 ms key the radio and a single press unkeys. It is a per-car setting, recommended where the play/pause key is easy to knock, and adds about half a second before keying.

```mermaid
flowchart TD
  start["A media command arrives"] --> tx{"Transmitting now?"}
  tx -->|yes| unkey["Unkey, whatever the command"]
  tx -->|no| src{"Pause from a car key?"}
  src -->|"no: play, skip, voice, system"| other["Tune, change a setting, or ignore"]
  src -->|"yes: wheel, console, screen or media button"| ready{"PTT enabled, radio free?"}
  ready -->|no| refuse["Refuse: tone, reason on screen"]
  ready -->|"yes, and a double press if that mode is on"| key["Key the radio"]
```

Every path except the last ends without keying, so a stray play, pause or voice command can at worst unkey the radio.

**Bluetooth PTT button.** The only way to get true hold-to-talk in the car. Buttons that pretend to be a media remote just send play/pause, so they behave like a wheel key. Bluetooth LE buttons with their own press-and-release service, as used by push-to-talk voice apps, give real hold-to-talk; the app keeps the connection from its background service. Phase 1 supports one tested LE button model; others can follow.

**Spike S2 records, for each test car:** which keys reach the app, how the progress bar responds to the knob (questions above), which controller they come from, whether long presses send seek commands, the delay from press to command, and any play or pause the car sends by itself on connect, disconnect or a call.

## Phone screen

The app can use the car display and the phone's own screen at the same time, and the phone screen isn't bound by Android Auto's templates, so it can show the spectrum and waterfall. The limit there is road law, not Google.

**How both screens work together**

- While Android Auto projects the media player to the car, the phone stays usable and the app's ordinary phone screen can be open.
- Both screens are views of the one media service, so frequency, mode, TX state and PTT always agree. PTT pressed on either screen is the same PTT.
- The phone screen is ordinary Android UI: any layout, custom drawing and touch, including tap-to-tune.

**Phase 1 phone view.** Two views on the phone:

- **Status view** (the default, and the only one while driving): large frequency and mode, S-meter, TX state with the time left, the latest decoded text, and a large PTT button. It mirrors the car display, for a phone mounted where a radio head would sit.
- **RF waterfall** (parked or passenger): the radio's own spectrum scope as a spectrum trace and scrolling waterfall, up to ±500 kHz around the dial, with tap and drag to tune.

**RF waterfall design**

| Item | Phase 1 design |
| --- | --- |
| Source | The radio's scope lines, which PiRO already relays as tag `0x02` frames when the scope is enabled on the server (`CIV_SCOPE_ENABLED`). No new radio work |
| Data use | About 490 bytes a line; the line rate is still to be measured. The app turns scope frames on with `setStreams` only while the view is visible, and asks for at most 10 lines a second (proposed extension) |
| Display | Spectrum trace above a scrolling waterfall; frequency scale in MHz; markers for the dial frequency and the receive passband for the current mode |
| Tap to tune | Tap a signal to tune to it, rounded to 100 Hz in SSB and 10 Hz in CW and data modes, with `setFrequency` |
| Drag to tune | Drag the waterfall sideways to move the dial, like turning a knob; requests are sent at most 10 times a second |
| Span | Pinch, or a span button, steps through the radio's spans of ±2.5 kHz to ±500 kHz with `setScopeSpan`. The span is the radio's, so it changes for every client |
| Without the scope | If the server's scope is off, the view says so and how to turn it on; the status view still works |

PiRO's own scope drawing code is AGPL and can't be reused; the view is written from the protocol spec, which describes the scope line format. An audio-passband waterfall, which needs no extra data, stays as a possible later fallback for poor mobile coverage.

**Road rules.** Australian Road Rules restrict what a driver may look at on a display or phone while the vehicle is moving, and a waterfall is unlikely to count as a driver's aid. Check your state's version before relying on it. The app should therefore:

- show the waterfall and spectrum views only when parked, or to a passenger who confirms it each trip;
- detect driving from Android Auto's connection state together with activity recognition or GPS speed, and switch the phone back to the status view when moving;
- keep everything a driver needs on the car display, so the phone is never required.

## PTT design and safety

PTT is a toggle with three independent time limits, because a car control sends one press, not press-and-hold, and a mobile link can vanish mid-over.

**Keying sequence**

1. Driver presses PTT. The app plays a short key-up tone through the car speakers and mutes receive audio.
2. The app sends `setPtt {value: true, leaseMs: 3000}` and opens the microphone. It sends the first Opus mic frame only after the result arrives, because PiRO plays any mic audio it receives straight to the radio.
3. While keyed, it sends `renewPtt` every second and counts down the client time limit on the title line. It never re-sends `setPtt {value: true}`, which would restart the server's 10-minute watchdog.
4. A second press, the time limit, a lost connection, an incoming phone call or audio-focus loss ends the over: the app stops sending mic frames first, then sends `setPtt {value: false}`, plays an unkey tone and unmutes receive.

**Time limits**

| Layer | Default | Purpose |
| --- | --- | --- |
| Client over limit | 60 s (settable 15 to 180 s), warning tone 10 s before | Stops a forgotten toggle |
| Server PTT lease (proposed extension) | 3 s lease, renewed every 1 s; released when it lapses | Unkeys within about 3 s when the phone loses signal; in v145 release waits for the WebSocket to be dropped, 15 to 30 s |
| Server PTT watchdog (exists) | 10 minutes from the last `setPtt {value: true}` | Licence requirement, last line of defence |

**Rules**

- PTT is off until enabled on the phone screen, with the operator's callsign entered and a one-time acknowledgement that they are responsible for lawful operation.
- Only a deliberate PTT press keys the radio. Pause commands caused by audio focus, calls or Android Auto disconnecting always unkey and never key.
- After any reconnect the app comes back in receive and never re-keys by itself.
- PTT is refused while the server reports `transmitting` from another client, a LAN-server takeover, an app mode in use, or no audio.
- Against a v145 server (no lease), the app shortens its own over limit to 30 s and warns that a lost connection may leave the radio keyed for up to 30 s more.
- A `rig-error` about releasing PTT is shown as a full-screen alert on both screens with an alarm tone.
- The radio's own menu must route USB audio for voice (MOD input for DATA OFF includes USB), as it does for PiRO's web PTT today.

On legality: the plan follows the view that a car-control PTT is comparable to a hand-held PTT microphone. It doesn't depend on Google accepting PTT in a Play-listed app; that is a separate distribution question (see [Risks](#risks-and-open-questions)).

## Licensing

The client can stay free of AGPL obligations if it is a separate program that talks to PiRO only over the WebSocket protocol and contains no PiRO code. PiRO is AGPL-3.0-only (its bundled DeepCW and HamNoise models are AGPL too), so the separation has to be real and documented. This is an engineering plan, not legal advice: have an IP lawyer review it before selling the app.

**Rules for the client project**

1. **No PiRO code in the client.** Nothing copied, translated or ported from the PiRO repository, including `src/client/audio-codec.js` (ADPCM), `rpc.js`, `scope.js` and the S-meter and VSWR tables. The ADPCM decoder follows the standard WAV IMA ADPCM block format; S-meter scaling comes from Icom's documentation and the client's own calibration.
2. **Work from the protocol spec, not from PiRO's source.** The client team's reference is the [PiRO client protocol specification](protocol-spec.md). If all of PiRO's protocol code and docs are the PiRO author's own work, that spec can be published under CC BY 4.0 so anyone, including a company, can build clients from it. If others contributed, check their contributions first.
3. **Permissive dependencies only.** Allowed: Apache-2.0, MIT, BSD (AndroidX Media3, OkHttp, Kotlin coroutines; Opus through Android's built-in MediaCodec). Not allowed: GPL, LGPL, AGPL. A licence check runs in CI and fails the build on anything else.
4. **Don't ship PiRO inside the app.** Users install PiRO on their own Pi. A ready-made Pi sold with PiRO on it must meet AGPL terms (source offer), which doesn't affect the app.
5. **Server changes stay AGPL and go upstream, with permission.** The PiRO repository is read-only for this project; each extension is made there only once permission is granted for it, and is then published in the PiRO repository. AGPL section 13 requires offering source to network users anyway.
6. **Keep a clean record.** The client repository records that it was built from the spec, and its contributors don't paste from PiRO.

## Server changes

Four small changes to PiRO, all opt-in and backward compatible, so existing web clients keep working. The PiRO repository is read-only for this project, so each change needs permission before it is made; until then the client runs in compatibility mode against v145. The protocol spec's Proposed extensions section defines them exactly; this table says why the client needs each.

| Change | What it does | Why the client needs it |
| --- | --- | --- |
| Protocol version and `hello` | `connected` snapshot carries `protocol` and `features`; clients may send `hello {client, version}`. | A separately released app can detect an old or incompatible server and fall back to compatibility mode. |
| Access token | New `PIRO_TOKEN` setting; when set, a WebSocket upgrade without the token (`Authorization` header, or `token` query parameter for browsers) is refused with HTTP 401. | The car connects over mobile data. A VPN stays the recommended setup, but a commercial client shouldn't rely on the network alone. |
| PTT lease | `setPtt {value: true, leaseMs}` plus a new `renewPtt` request from the owner; PTT is released when the lease lapses. Renewing doesn't restart the 10-minute watchdog. | Unkeys within about 3 s of the phone losing signal, instead of 15 to 30 s. |
| Stream selection | New `setStreams {scope, scopeMaxRate, ft8Spectrum, pictures}` per connection. | Scope data flows only while the phone's RF waterfall is open, at a capped line rate; picture data never. |

Optional for phase 1: a shared saved-frequency list held by the server, so the web app and the car show the same list. The plan assumes the client stores its own list unless this is added.

**Without the changes (compatibility mode):** PTT release on a lost link can take 15 to 30 s, access control is the VPN alone, scope data reaches every client whenever the server's scope is on, and the server is identified only by its build number (`appVersion`).

## Milestones

Two weeks of spikes come first, because the car microphone and steering-wheel keys decide how PTT works; the rest is ordinary app work.

| Workstream | Weeks |
| --- | --- |
| Spikes S1 to S4 | 1 to 2 |
| Gate: mic and key routes chosen | end of week 2 |
| Protocol spec and server changes | 2 to 4 |
| Receive media app | 3 to 7 |
| Phone view and RF waterfall | 8 to 9 |
| PTT and mic audio | 10 to 12 |
| Hardening and licence audit | 12 to 14 |
| **Sideload beta to testers** | **end of week 14** |

**Spikes** (each a throwaway prototype on the Desktop Head Unit and at least one real car)

- **S1 Car microphone:** can the app record from the car's mic during Android Auto, directly or through Bluetooth hands-free, and with what delay and quality?
- **S2 Car keys:** which of play/pause, next and previous reach the app's media session, how the progress bar responds to the knob, on wired and wireless Android Auto?
- **S3 Audio path:** Opus decode and encode through MediaCodec, measured end-to-end latency from radio to car speaker and car mic to radio.
- **S4 Media screen limits:** how many custom buttons show, how often title and artwork can update, how long subtitles can be.

**Exit criteria**

1. **Gate:** a written choice of mic route and PTT control, with a fallback (Bluetooth PTT button, headset).
2. **Protocol spec and server changes:** spec open points closed; the extensions for which permission is granted merged into PiRO with tests; a fake server built from the spec for the client's automated tests.
3. **Receive media app:** one hour of continuous listening over mobile data and VPN with no manual reconnects; tuning from the wheel, the console and by voice.
4. **Phone view and RF waterfall:** status view in step with the car display; waterfall keeps up with the scope without receive-audio dropouts on a mid-range phone; tap and drag tune correctly in USB, LSB and CW; scope data stops within a second of the view closing; switches to the status view when driving is detected.
5. **PTT and mic audio:** keys and unkeys every time in 50 tries into a dummy load, from every car control the gate chose; no mic audio reaches the radio outside an over; lease releases within 3 s when mobile data is turned off mid-over (or, in compatibility mode, the 30 s limit and warning work); then a real QSO.
6. **Hardening and licence audit:** reconnects, calls and navigation prompts handled; compatibility mode tested against an unmodified v145 server; CI licence report clean; lawyer review booked.
7. **Sideload beta:** signed build on the Play internal testing track for a small group of operators.

## Risks and open questions

| Risk | Impact | Mitigation |
| --- | --- | --- |
| Car microphone isn't available to a media app (S1) | In-car TX falls back to the phone mic, which is poor in a moving car | Route through Bluetooth hands-free (as voice-chat apps do); otherwise recommend a Bluetooth headset or PTT mic |
| Cars don't pass play/pause, next/previous or progress-bar seeks to the app consistently (S2) | Steering-wheel PTT or knob tuning doesn't work in some cars | Screen PTT button on both screens; Tune list; Bluetooth PTT and knob accessories as the reliable option |
| Google rejects a media app with a transmit control | No public Play listing | Phase 1 ships by sideload and internal testing; decide on a listing (or a receive-only Play build) after review feedback |
| Mobile data drops and latency | Choppy audio, late unkey | Opus at 24 kbit/s, jitter buffer of about 200 ms, PTT lease, unkey on disconnect |
| Scope data sent to every client in v145 | Mobile data use above the audio's on servers with the scope on | Stream selection with a scope rate cap. Against a v145 server the scope can't be turned off per client, so the app warns about data use when the server's scope is on |
| Server changes not permitted or delayed | No lease, token or stream control | Compatibility mode with a shorter over limit; extensions are small and already specified |
| PiRO protocol changes | Client breaks after a server update | `protocol` version check; the spec is versioned and the fake server is kept in step with it |
| Driver uses the phone's waterfall or spectrum view while moving | Breach of road rules | Waterfall and spectrum only when parked or for a confirmed passenger; driving detection switches to the status view |
| Licence contamination | Client becomes subject to AGPL | Licensing rules above, CI licence check, lawyer review before launch |

**Open questions**

- Which cars and head units are the test fleet? At least one wired and one wireless Android Auto car.
- Is a Bluetooth PTT button an acceptable required accessory if S2 fails in common cars?
- Should a Bluetooth tuning knob with a PTT button be developed as an accessory, for true hold-to-talk and for cars where progress-bar tuning fails? Decide after spike S2.
- Product name and branding for the commercial app, separate from "PiRO"?
- Minimum Android version: Android 10 (needed for MediaCodec's Opus encoder) is assumed.
