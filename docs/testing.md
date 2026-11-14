# Testing the test build

The test build plays PiRO's receive audio in Android Auto, tunes with the steering-wheel skip keys and with the console knob on the progress bar, and logs everything the car sends. **It can transmit**: PTT from the car's play/pause key or the phone, once turned on in settings. The phone also has a full-screen RF waterfall. Its job is to answer spikes S1 (car microphone), S2 (car controls) and S3 (audio delay) from the [phase 1 plan](phase1-plan.md#milestones).

## What you need

- An Android phone with Android 10 or later.
- The phone able to reach PiRO: on the home network, or over the VPN when away.
- PiRO with audio enabled. The app asks for Opus and falls back to ADPCM; check that compressed audio already works in PiRO's web app when away from home.
- For the car test: a car with Android Auto, or Google's Desktop Head Unit (DHU) on a computer.

## Install

1. Download the APK: on GitHub, open **Actions**, then the latest **Build** run for the branch, and download the `piro-auto-debug-apk` artifact (a zip holding `app-debug.apk`).
2. Install it, either:
   - with a USB cable and adb: `adb install -r app-debug.apk`, or
   - by copying the file to the phone and opening it (allow installs from that app when asked).
3. Open **PiRO Auto**, allow notifications, enter PiRO's address (for example `ws://192.168.1.20:8080/`) and tap **Connect**. The status should show the frequency and mode, and receive audio should play on the phone.

## If PiRO uses HTTPS

PiRO serves HTTPS when it has a certificate (`TLS_CERT_PATH` and `TLS_KEY_PATH` in its settings), which is usual because browsers only allow the microphone over HTTPS. Then:

- Use a `wss://` address, for example `wss://piro.<your-tailnet>.ts.net:8080/`. A `ws://` address is dropped straight away; the log shows "unexpected end of stream" and a hint.
- The phone must trust PiRO's certificate. If it doesn't, the log shows "Trust anchor for certification path not found". Fix it one of two ways.

**Give PiRO a Tailscale certificate (recommended).** Every device then trusts it, browsers included, with no warnings and nothing installed on the phone.

1. In the Tailscale admin console, under DNS, turn on MagicDNS and HTTPS Certificates.
2. On the Pi, in a folder PiRO can read, run `sudo tailscale cert <pi-name>.<your-tailnet>.ts.net`. It writes a `.crt` and a `.key` file.
3. Point PiRO's `TLS_CERT_PATH` and `TLS_KEY_PATH` at those two files and restart PiRO.
4. The certificate lasts about 90 days. Run the same command again before then (a monthly cron job works) and restart PiRO.

**Or install PiRO's certificate authority on the phone.** Test builds trust certificate authorities installed by the user; release builds won't.

1. Find the file: for mkcert, `rootCA.pem` in the folder `mkcert -CAROOT` prints; for a plain self-signed certificate, PiRO's certificate file itself.
2. Copy it to the phone. In Settings, open Security (on some phones Security and privacy, More security settings, Encryption and credentials), then **Install a certificate**, **CA certificate**, and pick the file. The menu names vary by phone maker.

## Let Android Auto show the app

Android Auto hides sideloaded apps until developer settings allow them:

1. Open the Android Auto settings on the phone (Settings, Connected devices, Connection preferences, Android Auto; or the Android Auto app).
2. Tap **Version** at the bottom about ten times until developer settings are enabled.
3. From the three-dot menu, open **Developer settings** and turn on **Unknown sources**.
4. Connect to the car (or start the DHU). PiRO Auto appears in the car's app list as a media app.

## What to test and record

Tap **Mark** (in the car's player, or on the phone) before each test, so the log shows where each one starts. Every line in the log says what arrived and which app sent it.

**S2: car controls**

| Test | What to do | What the log should show |
| --- | --- | --- |
| Skip keys | Press steering-wheel next, then previous | `SEEK_TO_NEXT` or `SEEK_TO_PREVIOUS` with the sending app, then a `tune` line. The radio really tunes by one step (1 kHz in SSB, 100 Hz in CW and data, 5 kHz in FM) |
| Long press | Hold next, then previous | Whether `SEEK_FORWARD`/`SEEK_BACK` arrive (ten steps) or nothing |
| Play/pause | Press play/pause on the wheel, the console and the screen | `PLAY_PAUSE` with the sending app; audio mutes and unmutes. In phase 1 this becomes PTT |
| Knob tuning | Select the bar with the console knob and turn it a few clicks each way, slowly and then fast; also drag it on the touchscreen | A `seek` line per click (position, change, clicks, click size) and a `tune` line: the radio tunes one knob step per click (100 Hz in SSB and AM, 10 Hz in CW and data, 5 kHz in FM, at Normal rate) |
| Tune rate | Tap Rate in the car, then turn the knob | The button reads Fine, Normal or Fast; the step per click changes ten-fold each way |
| Bar ends | Keep turning one way until the bar nears an end | A `seek` line ending "bar back to the middle"; note whether the bar jumps back and whether the next click still tunes the right way |
| Bar movement | Leave it alone for a minute | Whether the bar stays where you left it or creeps forward |
| Custom button | Tap Mark in the car | A `mark` line from Android Auto |
| Unprompted commands | Start the car, stop it, take a phone call, let navigation speak | Any play, pause or `focus` lines nobody asked for |

**S3: audio delay**

- With a known signal (a beacon, or someone keying a handheld near the antenna), compare when you hear it on the station's own speaker and in the car. A phone stopwatch is enough for a first figure.
- Watch the phone's audio line: `queued` is the jitter buffer (200 to 500 ms by design); `gaps` and `dropped` count interruptions.
- Each `setFrequency took N ms` line also measures the round trip to the radio, an open point in the [protocol spec](protocol-spec.md#open-points).

## PTT and the microphone (spike S1)

**Before transmitting:** use a frequency you may transmit on and that is clear, or a dummy load; identify with your callsign as usual. Turn off any digital mode left running in PiRO's web app (SSTV, FT8, WSPR and so on): PTT is refused while one runs, and the log says which. The radio's menu must take voice from USB (on the IC-7300, the MOD input for DATA OFF includes USB), as it does for PiRO's web PTT.

**Setting up** (on the phone's first page, under Push to talk):

1. Enter your callsign and tick the acknowledgement; then turn on **PTT** and allow the microphone.
2. Choose the microphone: the phone's, or the car's over Bluetooth hands-free.
3. Tap **Mic test** and speak for 5 s. Nothing is transmitted. The log shows which microphone Android used and how loud it was.

**How PTT works in this build**

- Tap the phone's PTT button, or press play/pause in the car (wheel, console or screen), to key; press again to unkey. Only presses from Android Auto or this app can key; pauses from anything else (Assistant, a phone call) only unkey.
- A short tone sounds on key-up and on unkey; receive audio mutes while transmitting.
- Each over stops by itself after 30 s, with a warning tone 10 s before. PiRO 146 has no PTT time limit for lost connections, so if the link drops mid-over the radio can stay keyed for up to 30 s more; an alarm tone sounds on the phone if that happens.
- The app always comes back in receive after a reconnect.

| Test | What to do | What the log should show |
| --- | --- | --- |
| Mic test, phone | Mic test with the phone microphone, phone screen on | `Android routed the microphone to: phone's built-in microphone`, and a peak level well above -60 dBFS when you speak |
| Mic test, car | Choose the car microphone, connect the car, Mic test | Which device Android used (`Bluetooth hands-free` means the car's), and the level |
| Mic test, screen off | As above with the phone locked and the car showing PiRO Auto | Whether the frames are `ALL SILENT`: Android may block the microphone for an app that isn't on screen |
| Short over from the phone | PTT button, say your callsign, PTT button | `keying`, `On the air`, `Unkeyed`; the mic summary (frames, level); listen on another receiver |
| Short over from the car | Play/pause on the wheel, speak, play/pause | The same, with `pause from com.google.android.projection.gearhead` |
| Time limit | Key and wait | The warning tone at 20 s and `over time limit` at 30 s |

## The RF waterfall

Connect, then swipe left on the first page. The waterfall fills the screen; swipe right to go back. It needs PiRO's scope turned on (`CIV_SCOPE_ENABLED=true`). Tap a signal to tune to it; **Span −** and **Span +** set the radio's scope width (this changes it for every PiRO client). The screen stays on while the waterfall is showing. Use it parked or as a passenger.

## The controls page

Swipe left past the waterfall for buttons in three parts:

- **Band:** 160 m to 6 m, without 60 m (not an amateur band in Australia). Each band returns to the last frequency and mode used there, or to a voice frequency the first time.
- **Mode:** LSB, USB, AM, FM (voice, DATA off) and FreeDV (PiRO's FreeDV mode; choosing another mode turns it off). PTT works in FreeDV.
- **Functions:** Pre-amp (off, 1, 2), the radio's NR, PiRO's HamNoise and voice squelch, Notch, Filter (1, 2, 3), **Tune** (starts the antenna tuner; it transmits a carrier, so it needs PTT set up and asks first), **Mic gain** (the app's microphone level, -12 to +12 dB; PiRO can't set the radio's mic gain) and **TX power** (5 to 100 W).

Filled buttons are on. If another user's digital mode is running in PiRO (SSTV, FT8...), band and mode buttons ask before changing anything. Settings changes are refused while the radio is transmitting. Pre-amp, NR, Notch, tuner and TX power are read from the radio in turn every 2 s, so a change on the radio's front panel shows within about 10 s.

## Voice commands

Google Assistant passes words to a media app only as **"Hey Google, play … on PiRO Auto"**:

| Say | Does |
| --- | --- |
| "Hey Google, play QSY to 7145 on PiRO Auto" | Tunes to 7.145 MHz (numbers of 1000 or more are kHz; smaller ones MHz: "QSY to 14.2") |
| "… play QSY up 5 on PiRO Auto" / "QSY down 2" | Tunes 5 kHz up / 2 kHz down (kHz unless you say hertz or megahertz) |
| "… play change to 40 meters on PiRO Auto" | The 40 m band button |
| "… play change to LSB on PiRO Auto" | The LSB mode button (also USB, AM, FM, FreeDV) |

A short tone means accepted, the low tone refused. Voice never keys the radio or starts the tuner; it is refused while transmitting, and band and mode changes are refused while another user's digital mode runs. Every command is logged with the exact words Assistant sent, e.g. `[voice] Assistant via com.google.android.projection.gearhead: "QSY to 7145" -> tune to 7.145.000`. On the phone's first page, **Voice commands** lets you type a phrase to try it.

## Car artwork (experiment)

On the phone's first page, **Car artwork** can show a spectrum snapshot as the album art in Android Auto: frequency and mode, the spectrum trace with the dial marker, and the last few seconds of waterfall. It is off by default and needs PiRO's scope on. Try it parked.

| Test | What to do | What to note |
| --- | --- | --- |
| Refresh | Set 10 s, then 5 s, then 2 s, and watch the car's now-playing screen for a minute each | Whether the image in the car changes at each `artwork` line in the log, lags, or stops changing |
| Look | Compare the car's image with the phone's waterfall | Size and sharpness on the car screen; whether the head unit crops or blurs it |
| Off | Set Off | `Car artwork cleared`; the car goes back to the default image |

## Send the results

Tap **Share** under the control log and send it, together with:

- the car make, model and year, and whether Android Auto is wired or wireless;
- the phone model and Android version;
- anything you noticed that the log can't show (how the screens looked, how the bar moved, how the audio sounded).

The log is also saved on the phone at `Android/data/com.vk3tr.piroauto/files/control-log.txt` (or `adb pull /sdcard/Android/data/com.vk3tr.piroauto/files/control-log.txt`).
