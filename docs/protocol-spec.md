# PiRO client protocol specification

Version 0.3 draft, 2026-11-13. Companion document: [Phase 1 plan](phase1-plan.md).

## Status and scope

This spec describes the subset of PiRO's WebSocket protocol that a voice-and-control client needs: rig control, receive and transmit audio, PTT, and the text that decoders produce. It describes PiRO build v145 (commit `8e265ea`) and is the reference the Android Auto client is built from, so the client never needs PiRO's source code.

- **Covered:** transport, message envelope, connect snapshot, the requests and events listed below, binary audio frames, scope lines, transmit rules.
- **Not covered:** digital-mode workflows (FT8/FT4, JTTY, Olivia, Feld-Hell, JS8, VARA, SSTV, EasyPal, radiofax, WSPR, FreeDV), CW paddle keying, band conditions, operator notes. Their messages exist on the same connection; a client that doesn't use them ignores them.
- **Proposed extensions** (protocol version, token, PTT lease, stream selection, relative tuning) are marked as proposed. A client must work without them against v145. The PiRO repository is read-only for this project, so each extension is added to PiRO only with permission.
- **Licence:** this document is intended to be published under CC BY 4.0, separately from PiRO's AGPL-3.0 code (see [Open points](#open-points)).

**Conventions**

- All JSON is UTF-8 in WebSocket text frames. Field names are case-sensitive.
- Frequencies are integers in Hz. Times are milliseconds since the Unix epoch unless stated.
- Multi-byte integers in binary frames are little-endian.
- "Must", "should" and "may" have their usual specification meaning.
- A client must ignore unknown event types, unknown fields and unknown binary tags. The server adds features often.

## Transport

One WebSocket per client carries everything: JSON control in text frames, audio and other live data in binary frames.

| Item | Value |
| --- | --- |
| URL | `ws://<host>:<port>/` or `wss://<host>:<port>/` (any path is accepted; the web app uses `/`) |
| Default port | 8080 (server setting `WS_PORT`); the same port serves the web app over HTTP(S) |
| TLS | Only when the server has a certificate configured (`TLS_CERT_PATH`, `TLS_KEY_PATH`). Certificates are usually self-signed or from a private CA, so a native client must let the user trust a specific certificate or CA. |
| Origin check | If the upgrade request has an `Origin` header, it must match the request's `Host` (or be in the server's `ALLOWED_ORIGINS`), otherwise the upgrade is refused. A native client should send no `Origin` header. |
| Authentication | None in v145. Access control is the network (VPN). See [Proposed extensions](#proposed-extensions). |
| Keepalive | The server sends a WebSocket ping every 15 s and drops a client that didn't answer the previous ping, so a dead client is dropped after 15 to 30 s. Clients must answer pings (standard WebSocket libraries do). |
| Largest client message | 8 MiB. A larger one closes the connection with code 1009. |
| Concurrent clients | Any number; all share one radio and one server state. |

**Slow clients.** When more than a limit of data is queued for one client (128 KiB if it receives raw PCM, 32 KiB if it receives Opus or ADPCM), the server skips that client's live binary frames (audio, scope, spectrum) until the queue drops below a quarter of the limit. JSON messages are never skipped. A client therefore hears a short gap rather than growing delay, and must tolerate missing audio frames.

**Reconnecting.** A client should reconnect with backoff after any close. On reconnect it receives a fresh connect snapshot and must rebuild its state from it. Per-connection settings (audio codec) are forgotten and must be sent again.

## Message envelope

Every JSON message is an object with a `type`. Client requests carry an `id`; the server answers each with exactly one result or error carrying the same `id`. Server events carry no `id`.

| Message | Direction | Shape |
| --- | --- | --- |
| Request | client to server | `{"id": "7", "type": "setFrequency", "value": 7150000}` (parameters sit beside `id` and `type`, not nested) |
| Result | server to client | `{"id": "7", "type": "result", "ok": true, "data": {"value": 7150000}}` |
| Error | server to client | `{"id": "7", "type": "error", "ok": false, "error": "<human-readable message>"}` |
| Event | server to client | `{"type": "frequency", "data": {"value": 7150000}}` |

**Rules**

- `id` is chosen by the client and echoed unchanged. A string counter is recommended. It must be unique among the client's outstanding requests.
- Results can arrive out of order; match them by `id`. Requests that reach the radio are serialised on the server, so a request may take a few hundred milliseconds. A client should time a request out after 5 s.
- Errors carry text meant for the operator, not a code. A client may show it as is. The fixed texts a client may want to recognise are in [Transmit rules](#transmit-rules).
- Unparseable JSON gets an error with `id: null` and the text `Malformed JSON`. A message without `type` gets `Missing "type"`. An unknown type gets `Unknown request type "<type>"`.
- **The requester is not sent the matching event.** When a client changes a setting, the server sends it the result and broadcasts the event to every other client. The requester must apply the result's `data` to its own state.
- Changes made elsewhere (another client, the radio's front panel, a feature changing a setting) arrive as events.

## Connect snapshot

The first message on every connection is a `connected` event whose `data` holds the server's whole current state. A client builds its state from it, then keeps it current from events.

| Field | Type | Meaning |
| --- | --- | --- |
| `frequency` | integer or null | Dial frequency in Hz; null until the radio has reported it |
| `mode` | object or null | `{mode, filter}`: `mode` is one of `LSB`, `USB`, `AM`, `CW`, `RTTY`, `FM`, `WFM`, `CW_R`, `RTTY_R`, `DV` (or a raw number for a mode the server can't name); `filter` is 1, 2, 3 or null |
| `dataMode` | boolean or null | The radio's DATA mode setting |
| `ptt` | boolean | PTT state as last set through PiRO |
| `transmitting` | boolean | True while the radio is, or may be, on the air (see [Transmit rules](#transmit-rules)) |
| `lanControl` | object | `{active, client}`: another program has the radio through PiRO's Icom LAN server |
| `smeter` | integer or null | Last S-meter reading, raw 0 to 255; poll for fresh values |
| `audio` | object or null | Null when the server has no audio. Otherwise `{enabled, sampleRate, channels, codecs, opusBitrate}`; `codecs` lists the formats this server can send, e.g. `["pcm", "opus", "adpcm"]` |
| `scope` | object or null | Null when the server's scope is off; `{enabled: true}` when it is on (see [Scope lines](#scope-lines)) |
| `voiceSquelch` | object | `{enabled, active}`; present only when audio is enabled |
| `hamNoiseEnabled` | boolean | HamNoise receive denoiser on |
| `rnnoiseLevel`, `rnnoiseLevelCount` | integer | RNNoise denoiser level and how many levels exist (0 is off) |
| `sttEnabled`, `stt` | boolean, object or null | Speech-to-text switch and status (see [Events](#events), `stt-status`) |
| `clients` | integer | Connected browser clients, including this one |
| `appVersion` | string or null | PiRO build, e.g. `"145"`; the only version signal in v145 |
| `screenTitle` | string | Station name the operator set for the web app |
| `stationCallsign`, `stationGrid` | string or null | Operator's callsign and grid locator, if set |
| `radioAddr` | integer or null | Radio's CI-V address (identifies the model) |
| `*Active` flags | boolean | `ft8Active`, `jttyActive`, `oliviaActive`, `hellActive`, `js8Active`, `varaActive`, `sstvActive`, `wsprActive`, `faxActive`, `easypalActive`, `freeDvActive`: a digital-mode feature is running (see below) |

The snapshot has many more fields for features outside this spec; a client ignores them.

**App modes.** If any `*Active` flag is true, another operator is using a digital mode and the radio's mode and audio belong to it. A voice client should show that state and should not change mode or key PTT without the operator confirming. Changes to these flags arrive in the `app-modes` event.

## Requests

These are the requests a voice-and-control client uses. Parameters go at the top level of the request; the result's `data` is shown in the third column. "Broadcast" names the event other clients receive.

| Request | Parameters | Result `data` | Broadcast to others |
| --- | --- | --- | --- |
| `getFrequency` | none | `{value}` Hz | none |
| `setFrequency` | `value`: Hz, 1 to 9,999,999,999; rounded to whole Hz | `{value}` (rounded) | `frequency` |
| `getMode` | none | `{value: {mode, filter}}` | none |
| `setMode` | `mode`: a mode name; `filter`: 1, 2 or 3 (optional, default 1) | `{value: {mode, filter}}` | `mode` |
| `getDataMode` | none | `{on}` | none |
| `setDataMode` | `on`: boolean | `{on}` | `data-mode` |
| `getFilter` / `setFilter` | set: `value`: 1, 2 or 3 (keeps the mode) | `{value}` | none (poll) |
| `getPreamp` / `setPreamp` | set: `value`: 0 off, 1 Amp 1, 2 Amp 2 | `{value}` | none (poll) |
| `getNoiseReduction` / `setNoiseReduction` | set: `on`: boolean (the radio's NR) | `{on}` | none (poll) |
| `getTxPower` / `setTxPower` | set: `watts`: number; scaled against a 100 W maximum | `{watts}` as the radio now reads | none (poll) |
| `getSMeter` | none | `{value}` raw 0 to 255 | none |
| `getSWR` | none (meaningful only while transmitting) | `{value}` raw 0 to 255 | none |
| `setPtt` | `value`: boolean | `{value}` | `ptt` |
| `setAudioCodec` | `codec`: `pcm`, `opus` or `adpcm` (must be in the snapshot's `audio.codecs`) | `{codec}` | none (this connection only) |
| `setVoiceSquelch` | `enabled`: boolean | `{enabled, active}` | `voice-squelch` |
| `setHamnoiseEnabled` | `enabled`: boolean | `{enabled}` | `hamnoise-enabled` |
| `setRnnoiseLevel` | `level`: integer, 0 to `rnnoiseLevelCount` minus 1 | `{level}` | `rnnoise-level` |
| `setSttEnabled` | `enabled`: boolean | `{enabled}` | `stt-status` |
| `setScopeSpan` | see [Scope lines](#scope-lines) | `{span}` | none |

**Notes**

- **Polling.** Filter, preamp, NR and TX power changes made on the radio's front panel or by another client are not broadcast. Poll them every 2 s or so, one at a time. Poll the S-meter about every 500 ms, and only one request at a time; the radio's serial link is slow and shared by all clients.
- **S-meter scale.** Icom's documented reference points are 0 for S0, 120 for S9 and 241 for S9 + 60 dB. The scale between them is not linear and varies by model; a client should calibrate per model.
- **HamNoise and RNNoise** are alternatives: turning one on turns the other off, which arrives as the other's event.
- **Errors from the radio.** A frequency the radio doesn't cover, or a setting it refuses, returns an error from the radio ("NG").

### Fast tuning

A client tuning from a knob, a progress bar, a drag on a waterfall or repeated key presses must send at most one `setFrequency` at a time and always the latest target, because every client shares one slow, first-come-first-served link to the radio.

How a client turns its input into frequency changes (for example, the Android Auto client's progress-bar mapping) is up to the client and not part of the protocol; on the wire, all fast tuning is `setFrequency`.

**Why it matters.** The server sends requests to the radio one at a time, in arrival order, over a 19,200-baud serial link. Each waits up to 1 s for the radio's answer. At most 64 requests can wait; beyond that a request fails at once with `CI-V queue full (<n> waiting); is the radio answering?`. A backlog of tuning requests delays every client's meter readings and settings, and a PTT-on request queues behind them (PTT-off goes ahead of the queue).

**Rules**

1. Keep at most one `setFrequency` in flight. While one is waiting, keep only the newest target and send it when the result arrives.
2. Send at most 10 `setFrequency` requests a second, even if the result comes back sooner.
3. Work out each new target from the client's own latest target, not from incoming `frequency` events, which lag behind during a burst.
4. When the burst ends (no new input for 300 ms and no request in flight), take the last result's `value` as the frequency.
5. A `frequency` event that arrives while the client isn't tuning comes from the radio's front panel or another client; adopt it as the new starting point.
6. Round targets to the client's tuning step before sending. The server rounds to whole hertz; the radio may round further to its own tuning step.
7. Stop fast tuning while `transmitting` is true; the server refuses `setFrequency` then, and each refusal costs a round trip.
8. If an app mode is active (any `*Active` flag), warn before tuning; FT8 and the other digital modes expect a fixed dial frequency.

Other clients receive one `frequency` event per request, so a burst at 10 requests a second reaches them as up to 10 events a second (see [Events](#events), Handling rules). The requester gets only the results.

**To measure:** the round-trip time of `setFrequency` on an IC-7300, which sets how close to 10 requests a second a client can usefully get.

## Events

Events arrive at any time as `{"type": "<event>", "data": {...}}`. These are the ones a voice-and-control client handles; it ignores all others.

| Event | `data` | When |
| --- | --- | --- |
| `connected` | the connect snapshot | First message on every connection |
| `clients` | `{count}` | Another client connected or disconnected |
| `frequency` | `{value}` Hz | Frequency changed by the radio or another client |
| `mode` | `{value: {mode, filter}}` | Mode or filter changed by the radio or another client |
| `data-mode` | `{on}` | DATA mode changed |
| `app-modes` | the `*Active` flags and their settings | A digital-mode feature started, stopped or was retuned |
| `ptt` | `{value}` | PTT set or released by another client, the server or the watchdog |
| `ptt-timeout` | `{pttWatchdogMs}` (and `lan: true` when it came from the Icom LAN server) | The PTT watchdog released a transmission that ran too long |
| `transmitting` | `{active}` | The radio started or stopped being, or possibly being, on the air |
| `lan-control` | `{active, client}` | A program on the Icom LAN server took or gave back the radio |
| `voice-squelch` | `{enabled, active}` | Squelch switched, or started or stopped working because the mode changed. Sent to every client, the requester included |
| `hamnoise-enabled` | `{enabled}` | HamNoise switched, or forced off |
| `rnnoise-level` | `{level}` | RNNoise level changed, or forced off (0) |
| `cw-text` | `{text}` | Decoded CW: a few characters, or a single space between words. Only while the radio is in CW |
| `rtty-text` | `{text}` | Decoded RTTY: one character at a time. Only while the radio is in RTTY |
| `stt-status` | `{available, reason, enabled, engine, phase, note, busy, waiting, voice, last}` | Speech-to-text state changed. `phase` is `off`, `starting`, `listening`, `paused` or `error` |
| `stt-text` | `{id, overId, part, time, durationSec, text, words, callsigns, seconds}`; or `{replace: true, overs: [...]}` just after connecting | An over, or part of a long one, was transcribed. Parts of one over share `overId`; `callsigns` lists callsigns spelled in it |
| `scope-error` | `{message}` | The scope failed. Show it on the waterfall view |
| `rig-error` | `{message}` | Serial or radio error, or a failed PTT release. Show it to the operator |
| `audio-error` | `{message, context?}` | Audio pipeline or a decoder failed. Show it |

**Handling rules**

- `frequency` and `mode` can arrive in quick bursts when someone turns the VFO knob. A client should update its display at most a few times a second.
- `stt-text` is a copy aid. `words` carries per-word probability (`p`) and a `low` flag for words under 0.4; a car display should show `text` only.
- `rig-error` about PTT ("Releasing PTT ... failed", "PTT watchdog fired but the force-off failed") means the radio may still be transmitting. A client must alert the operator prominently.

## Binary frames

Every binary WebSocket message starts with one tag byte that says what it holds; the rest of the message is the payload. One message is one frame.

| Tag | Name | Direction | Payload | Phase 1 client |
| --- | --- | --- | --- | --- |
| `0x01` | Raw audio | both | Signed 16-bit little-endian PCM, `audio.channels` channels (normally 1) at `audio.sampleRate` (normally 48,000 Hz). Any whole number of samples | Ignore when receiving (it asked for Opus); may send for testing on a LAN |
| `0x02` | Scope line | server to client | One line of the radio's spectrum scope (layout in [Scope lines](#scope-lines)) | Receive while the phone's RF waterfall is open |
| `0x03` | FT8 spectrum | server to client | Audio spectrum for the FT8 display, only while FT8 runs | Ignore |
| `0x04` | Feld-Hell columns | server to client | Received Feld-Hell picture columns | Ignore |
| `0x05` | SSTV line | server to client | One received SSTV picture line | Ignore |
| `0x06` | Fax line | server to client | One received radiofax line | Ignore |
| `0x07` | Opus audio | both | One raw Opus packet (no Ogg container), mono, 20 ms | Receive and send |
| `0x08` | ADPCM audio | both | One IMA ADPCM frame at 12,000 Hz (layout in [Audio formats](#audio-formats)) | Receive fallback; may send |

**Rules**

- A client must ignore binary messages with tags it doesn't handle, and empty binary messages.
- The server sends receive audio only in the format the client chose with `setAudioCodec`; raw audio (`0x01`) is the default until it does.
- The server sends scope lines (`0x02`) to every client whenever the scope is enabled on the server, whether the client wants them or not. On mobile data this can cost more than the audio itself; stream selection in [Proposed extensions](#proposed-extensions) lets a client turn them off and cap their rate.
- Audio, scope and spectrum frames can be skipped for a slow client (see [Transport](#transport)). Picture frames are never skipped.

### Scope lines

When the server has the scope enabled, every line the radio's spectrum scope produces is sent as one `0x02` frame. A client draws a spectrum trace and waterfall from them.

| Bytes | Content |
| --- | --- |
| 0 | Tag `0x02` |
| 1 | Scope mode: 0 Center, 1 Fixed, 2 Scroll-C, 3 Scroll-F |
| 2 | Receiver: 0 main, 1 sub (sub only on dual-receiver radios) |
| 3 to 6 | Unsigned 32-bit: in Center and Scroll-C, the centre frequency in Hz; in Fixed and Scroll-F, the lower edge in Hz |
| 7 to 10 | Unsigned 32-bit: in Center and Scroll-C, the span in Hz, which is the width on each side of the centre (100,000 shows centre ±100 kHz); in Fixed and Scroll-F, the upper edge in Hz |
| 11 | In Fixed and Scroll-F, 1 if the dial frequency is inside the range, 0 if not; 255 in Center and Scroll-C |
| 12 to end | One unsigned amplitude byte per point, lowest frequency first. The number of points is the frame length minus 12 (475 on an IC-7300) |

**Rules**

- Points are spread evenly from the lower to the upper edge. A client must take the point count from each frame, not assume one.
- Amplitude is the radio's raw value. Icom documents 0 to 160 on the IC-7300; other models may differ, so a client should scale per model and let the operator adjust the reference level.
- The server puts the scope in Center mode when it starts, and the radio then keeps the centre on the dial frequency. Other clients or the radio's front panel can change the mode or span, so a client reads both from every frame.
- The snapshot field `scope` is null when the server's scope is off and `{enabled: true}` when it is on. Scope failures arrive as a `scope-error` event, `{message}`.

**Span request**

| Request | Parameters | Result `data` | Notes |
| --- | --- | --- | --- |
| `setScopeSpan` | `spanHz`: the wanted width each side of centre | `{span}`, the span applied | Puts the scope in Center mode. The radio offers 2,500, 5,000, 10,000, 25,000, 50,000, 100,000, 250,000 and 500,000 Hz; a value in between is rounded up. Refused while transmitting. Changes the scope for every client |

## Audio formats

A remote client should receive Opus and send Opus; ADPCM is the fallback for a device without a usable Opus codec, and raw PCM is for a LAN.

```mermaid
sequenceDiagram
  participant C as Android client
  participant S as PiRO server
  Note over C,S: Connect
  C->>S: WebSocket upgrade, no Origin header
  S->>C: connected: the whole state snapshot
  C->>S: setAudioCodec with codec opus
  S->>C: result: codec opus
  Note over C,S: Receive
  S-->>C: 0x07 Opus frames, one every 20 ms, plus events
  C-->>S: getSMeter about every 500 ms, settings every 2 s
  Note over C,S: Transmit
  C->>S: setPtt with value true
  S->>C: result, and other clients get ptt and transmitting
  C-->>S: 0x07 mic frames, sent only while keyed
  C->>S: setPtt with value false, after the last mic frame
  S->>C: result, and receive audio carries on
```

The server writes any microphone audio it receives straight to the radio, whether or not PTT is on, so the client is responsible for sending mic frames only between its two `setPtt` requests.

**Opus (tag `0x07`)**

| Item | Receive (server to client) | Transmit (client to server) |
| --- | --- | --- |
| Channels | 1 | 1 (must be mono) |
| Sample rate | 16,000 Hz | Any Opus rate; 16,000 Hz recommended |
| Frame | 20 ms (320 samples), one packet per message | 20 ms recommended, one packet per message |
| Bit rate | About 24 kbit/s (snapshot `audio.opusBitrate`) | About 24 kbit/s recommended |
| Encoder | Opus "audio" application (not "voip"), because radio audio includes tones | Either application |

Packets are bare Opus packets as defined in RFC 6716, with no Ogg or other container. A decoder that needs an identification header (Android's MediaCodec does) can be given a standard OpusHead for 1 channel, 16,000 Hz, pre-skip 0. Lost or skipped packets should be concealed by the decoder or replaced with silence.

**IMA ADPCM (tag `0x08`)**

Each message is one 20 ms block of 240 samples at 12,000 Hz, mono, in the same layout as a mono IMA ADPCM block in a WAV file (format tag 0x0011):

| Bytes | Content |
| --- | --- |
| 0 to 1 | First sample, signed 16-bit little-endian; also the decoder's starting predictor |
| 2 | Starting step index, 0 to 88 |
| 3 | 0 (reserved) |
| 4 onwards | One 4-bit code per following sample, low nibble first; an unused final nibble is 0 |

Decoding uses the standard IMA ADPCM step table (89 entries) and index adjustment table. Each block carries its own starting state, so a lost block affects nothing after it. A full block is 124 bytes. A client may send ADPCM as microphone audio too.

**Raw PCM (tag `0x01`)**

Signed 16-bit little-endian at the snapshot's `audio.sampleRate` (normally 48,000 Hz), mono. About 768 kbit/s, so only for a LAN. Microphone messages must hold whole samples and at most 500 ms of audio; this limit also applies to the decoded length of a compressed message.

**Latency.** The server sends audio as it captures it. A client should keep a jitter buffer of about 200 ms on mobile networks and drop audio rather than let the buffer grow. While the voice squelch is working, the server delays receive audio by 0.3 s.

## Transmit rules

The server keeps the radio safe with a PTT owner, a fixed 10-minute watchdog and refusals while transmitting; a client adds its own limits on top but must not rely on the server alone.

**PTT ownership**

- `setPtt {value: true}` keys the radio and makes the requesting connection the PTT owner. The server does not stop a second client from keying or unkeying; the most recent client to key is the owner.
- If the owner's connection closes, the server releases PTT. A connection that stops answering pings is closed after 15 to 30 s, so on a lost mobile link the radio can stay keyed that long (see [Proposed extensions](#proposed-extensions), PTT lease).
- Any client may send `setPtt {value: false}`.
- The server does not check PTT before playing microphone audio (see [Audio formats](#audio-formats)), and it doesn't mix or arbitrate microphone audio from two clients.

**Watchdog.** Every `setPtt {value: true}` starts a 10-minute timer (a fixed setting in v145). When it runs out, the server unkeys the radio and broadcasts `ptt-timeout` then `ptt {value: false}`. Sending `setPtt {value: true}` again restarts the timer, so a client must never re-send it to keep a transmission going.

**Refusals**

| Condition | Requests refused | Error text |
| --- | --- | --- |
| `transmitting` is true | `setFrequency`, `setMode`, `setDataMode`, `setFilter`, `setTxPower`, `setRxGain`, `setPreamp`, `setNoiseReduction`, `setNoiseBlanker`, `setNotch`, `setTuner`, `setScopeSpan`, and digital-mode switches that would change the mode | `Can't change that while transmitting.` |
| A CW transmission hasn't been confirmed finished | `setPtt {value: true}` | `The radio may still be sending CW; receive has not been confirmed.` |
| `lanControl.active` is true | Every request; microphone audio is also ignored | `Paused: <client> has control of the radio over the LAN.` |

**`transmitting` versus `ptt`.** `ptt` reflects PTT set through PiRO. `transmitting` is wider: it is also true while PiRO waits for the radio to confirm it has stopped, and while CW is being keyed. A client should show the radio as on the air whenever `transmitting` is true, and disable tuning controls then.

**Client obligations**

1. Send microphone frames only after the `setPtt {value: true}` result arrives and stop before sending `setPtt {value: false}`.
2. Unkey on any local fault: lost connection, microphone error, audio focus loss, an incoming phone call.
3. Never re-key automatically after a reconnect.
4. Enforce its own transmission time limit, well under 10 minutes.
5. Treat a `rig-error` about releasing PTT as "the radio may still be transmitting" and alert the operator.

## Proposed extensions

Four additions to PiRO make a remote client safer and cheaper on mobile data, and a fifth, optional one makes fast tuning simpler. All are proposed, not in v145; each is opt-in, so existing web clients and older servers keep working. The PiRO repository is read-only for this project, so each is made only with permission.

**1. Protocol version and features**

- The `connected` snapshot gains `protocol` (integer, starting at 1) and `features` (array of strings, e.g. `["token", "pttLease", "streams"]`).
- `protocol` goes up only for changes that break existing clients. New optional features are announced in `features` alone.
- A snapshot without `protocol` is a v145-era server: the client runs in compatibility mode (no lease, no stream control) and tells the operator.
- Optional request `hello` with `{client, version}` (e.g. `"PiRO Auto"`, `"1.0.0"`); result `{protocol, features}`. The server may log the client name and show it in place of "the browser" in messages.

**2. Access token**

- New server setting `PIRO_TOKEN`. When set, a WebSocket upgrade without the right token is refused with HTTP 401 before the connection opens.
- A native client sends `Authorization: Bearer <token>`. A browser can't set headers on a WebSocket, so the server also accepts a `token` query parameter (`wss://host:8080/?token=...`); the web app asks for the token once and remembers it.
- The server compares tokens in constant time. Over plain `ws://` the token travels unencrypted, so a token without TLS assumes a VPN.

**3. PTT lease**

- `setPtt {value: true, leaseMs}`: `leaseMs` from 1,000 to 10,000. Without it, behaviour is exactly as in v145.
- New request `renewPtt` (no parameters): extends the lease by `leaseMs` from now. Only the current owner may renew; otherwise the error is `PTT is not held by this client.` Renewing does not restart the 10-minute watchdog.
- If the lease runs out, the server releases PTT as it does when the owner disconnects, and broadcasts `ptt-timeout {reason: "lease"}` then `ptt {value: false}`.
- A client renews every third of `leaseMs` (every 1 s for a 3 s lease). `renewPtt` is a JSON message, so it is never skipped as a live frame.

**4. Stream selection**

- New request `setStreams` with any of `{scope, scopeMaxRate, ft8Spectrum, pictures}` (booleans, except `scopeMaxRate`: the most scope lines a second this client wants, 1 to 30, with the server dropping lines in between); result is the full current selection. Applies to this connection only and is forgotten on disconnect.
- The server stops sending the deselected binary frame types to this client. Defaults are all true, as in v145.
- A car client sends `setStreams {scope: false, ft8Spectrum: false, pictures: false}` right after connecting, so mobile data carries only audio and JSON. When the phone's RF waterfall opens it sends `{scope: true, scopeMaxRate: 10}`, and turns the scope off again when the view closes.

**5. Relative tuning (optional, not needed for phase 1)**

- New request `tuneBy {deltaHz, stepHz?}`: the server adds `deltaHz` to the radio's current frequency, rounds to `stepHz` if given, and sets it. Result `{value}`, the frequency set; other clients get the usual `frequency` event.
- If `tuneBy` requests arrive faster than the radio takes them, the server adds the waiting deltas together and sends one `setFrequency`, so a fast knob never builds a queue.
- It removes the race when the front panel or another client tunes during a burst, because the server, not the client, holds the starting frequency.
- The [Fast tuning](#fast-tuning) rules give the same result with `setFrequency` alone, so this is a later improvement. Announced as `tuneBy` in `features`.

**Order after connecting** (with all extensions): `hello`, `setStreams`, `setAudioCodec`, then normal operation.

## Open points

This spec was written from PiRO's source and documentation at build v145; the items below still need checking against a running server and radio, or a decision.

- [ ] **Licence of this spec.** Confirm that the protocol code and docs it describes are all the PiRO author's own work before publishing it under CC BY 4.0. If others contributed, get their agreement or describe only what can be observed on the wire.
- [ ] **Scope traffic.** Measure the data rate of scope lines (`0x02`) on an IC-7300 with the scope enabled, to set the default `scopeMaxRate`, and check how much the scope's extra serial traffic slows meter and settings polling. Confirm the amplitude range (0 to 160 on the IC-7300) on each supported model.
- [ ] **Opus on Android.** Confirm MediaCodec decodes the server's 16 kHz packets with a synthesised OpusHead, and that its encoder's 20 ms packets decode on the server, on at least two phone models.
- [ ] **PTT result timing.** Measure the delay from `setPtt {value: true}` to the result and to the radio actually transmitting, to set how long the client waits before sending the first mic frame.
- [ ] **S-meter calibration.** Record raw `getSMeter` values against a signal generator for each supported radio model.
- [ ] **Reconnect behaviour.** Check that features a voice client relies on (speech-to-text, voice squelch, HamNoise) are not turned off when the last client disconnects for a moment, for example when a phone changes cell.
- [ ] **Extension review.** Agree the proposed extensions and get permission for each change to PiRO, then move them into the main sections when they ship in a PiRO build and bump `protocol` to 1.

## Change log

| Version | Date | Change |
| --- | --- | --- |
| 0.3 draft | 2026-11-13 | Fast tuning rules for knob and progress-bar tuning; optional `tuneBy` extension |
| 0.2 draft | 2026-11-13 | Scope line format and `setScopeSpan` added for the phone's RF waterfall; scope rate cap added to stream selection |
| 0.1 draft | 2026-11-13 | First draft from PiRO v145 |
