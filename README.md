# akebono

See and control your Android device from a browser, on any network. The Android device is the host. No root.

[Watch it](https://youtu.be/kSbgBnJQ3js): a browser in Canada controls an emulator in Japan (42 seconds, no sound).

**Status: early.** Pairing, picture, sound, touch and typing run end to end on an Android 17 emulator. Nothing has been tried on a phone yet, so
its hardware encoder, battery use and heat are unknown.

From a touch in the browser to the changed picture there, 60 touches each, with the browser in a GitHub data centre overseas and the emulator
(software encoding, 720 × 1600) in Japan, on 24 December 2026:

| Browser | Path | Network round trip | Median | Worst |
| --- | --- | --- | --- | --- |
| Chromium | Direct | 110 ms | 172 ms | 204 ms |
| Chromium | Through the relay | 113 ms | 205 ms | 337 ms |
| Firefox | Direct | 110 ms | 184 ms | 214 ms |
| Firefox | Through the relay | 122 ms | 176 ms | 232 ms |
| WebKit on Linux | Direct | 159 ms | 227 ms | 256 ms |

One run each, on machines that differ, so this does not rank the browsers. WebKit is Safari's engine; Safari itself has not been tried, and WebKit on
Linux did not connect through the relay over TLS.

There is no ready-made download: you build the app and run the server yourself. The shortest way:

## Try it at home

You need a computer with Go 1.27, JDK 21, Gradle 9.9 and the Android SDK (`ANDROID_HOME` set, licences accepted), and a device with Android 11
or newer, USB debugging on, in the same Wi-Fi as the computer and connected to it by USB.

```sh
git clone https://github.com/lkjsxc/akebono && cd akebono
(cd server && go run .) &                                                                    # the viewer page
(cd host && gradle :app:installDebug -Pakebono.server=http://localhost:8080)                 # the app
adb reverse tcp:8080 tcp:8080                                                                # the app finds the page through the cable
```

1. On the device open akebono: "Turn on", then "Share the screen". For touch and typing, press "Open settings" and switch akebono on.
2. Press "Pair a viewer", then "Send link", and open the link **on that computer**. Press "Allow" on the device.

These lines were followed as written on a fresh emulator, not yet with a phone. The picture goes over your Wi-Fi, not the cable. A browser on another computer, or away from home, needs
the server under a public `https://` address, because browsers allow the keys akebono uses only there or on `localhost`: see [Build](#build).

## What Android asks

Sharing the screen needs your approval on the device, again after a restart or a screen lock. Touch and typing need akebono
switched on in Accessibility settings, once; typing needs Android 13. Gamepads are not supported. Android 11 is the minimum.

## Moonlight

The [Moonlight](https://moonlight-stream.org) apps can connect too, from the same network only. **That picture is not encrypted**, so it is off
until you allow it on the device. See [docs/moonlight.md](docs/moonlight.md).

## Security

This section is about viewers in a browser.

Only paired viewers can reach the device through the server, and others only while a pairing link is out. Host and viewer hold private keys that cannot be exported, and sign every connection. Media and input are encrypted end to end
(DTLS-SRTP); the relay carries only ciphertext. While someone is connected the device shows a notification and, with touch enabled, a red frame.

While akebono's own screens are open on the device, viewers cannot touch or type, so none of them can let another one in. Removing a viewer
ends its session at once.

Two things to know: the server delivers the viewer page, so you must trust whoever runs it not to alter that page; and the STUN
servers (`AKEBONO_STUN`, by default Cloudflare's and Google's) see both ends' IP addresses, never the content.

## Build

- Server: `cd server && go test ./... && go build`. Settings are the `AKEBONO_*` variables in `server/main.go`. Its limits are per device,
  viewer and relay credential, not per address, so that it can stand behind a proxy that hides addresses (`server/limit.go`). Set `AKEBONO_JOIN_FILE` to a file with a secret code
  unless any device may use your server: without it a stranger can fill the relay.
- Host app: `cd host && gradle :app:assembleDebug`. Point it at your server with `-Pakebono.server=https://example.org`, and
  put the server's join code in the environment variable `AKEBONO_JOIN`. Anyone who has that APK can use your server, so share it privately.
  For `:app:assembleRelease`, name your key (alias `akebono`) in `AKEBONO_KEYSTORE` and its password in `AKEBONO_KEYSTORE_PASSWORD`.

Apache-2.0. See `LICENSE` and `NOTICE`.
