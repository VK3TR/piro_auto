# PiRO Auto

An Android app that brings a [PiRO](https://github.com/vk3tr/piro) remote station into the car through Android Auto: listen to the receiver, tune from the steering wheel and console, read decoded text, and key PTT from a car control. The phone's own screen adds a status view and, when parked, an RF waterfall.

Status: test build with PTT and an RF waterfall on the phone. See the [phase 1 plan](docs/phase1-plan.md) and [how to test](docs/testing.md).

## Documents

- [Phase 1 plan](docs/phase1-plan.md): scope, architecture, car controls, PTT safety, licensing, milestones and risks.
- [PiRO client protocol specification](docs/protocol-spec.md): the subset of PiRO's WebSocket protocol this app is built from.
- [Testing the test build](docs/testing.md): installing it, showing it in Android Auto, and what to record.

## Layout

| Module | What it holds |
| --- | --- |
| `protocol` | Plain Kotlin, no Android: message envelope, binary frame tags, scope lines, IMA ADPCM decoding. Unit-tested on the JVM. |
| `app` | The Android app: the Media3 media service Android Auto connects to, the WebSocket link to PiRO, and the phone screen. |

## Building

Needs JDK 17 or later and the Android SDK (platform 35). Point the build at the SDK with `ANDROID_HOME` or a `local.properties` file containing `sdk.dir=...`.

```bash
./gradlew build
```

`build` compiles both modules, runs the unit tests and lint, and runs `checkLicense`, which fails if any runtime dependency's licence isn't listed in `config/allowed-licenses.json`.

To try the app in Android Auto without a car, use Google's Desktop Head Unit with Android Auto's developer mode and "Unknown sources" turned on.

## Clean-room rule

This app is built from the protocol specification, not from PiRO's source code. PiRO is AGPL-3.0; nothing from its repository may be copied, translated or ported into this one, and only Apache-2.0, MIT or BSD licensed dependencies are allowed. See the Licensing section of the [phase 1 plan](docs/phase1-plan.md#licensing).
