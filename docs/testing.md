# Testing the test build

The test build is **receive only**: it plays PiRO's receive audio in Android Auto, tunes with the steering-wheel skip keys and with the console knob on the progress bar, and logs everything the car sends. It has no PTT and no microphone code, so it can't transmit. Its job is to answer spikes S2 (car controls) and S3 (audio delay) from the [phase 1 plan](phase1-plan.md#milestones).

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

## Send the results

Tap **Share** under the control log and send it, together with:

- the car make, model and year, and whether Android Auto is wired or wireless;
- the phone model and Android version;
- anything you noticed that the log can't show (how the screens looked, how the bar moved, how the audio sounded).

The log is also saved on the phone at `Android/data/com.vk3tr.piroauto/files/control-log.txt` (or `adb pull /sdcard/Android/data/com.vk3tr.piroauto/files/control-log.txt`).
