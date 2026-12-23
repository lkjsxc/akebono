# akebono

See and control your Android device from a browser, on any network. The Android device is the host. No root.

**Status: early.** Pairing, the picture and touch run end to end on an Android 17 emulator, on one machine. Sound and typing are written but
not yet tested, and nothing has been tried on a phone or between two networks.

## What Android asks

Sharing the screen needs your approval on the device, again after a restart or a screen lock. Touch and typing need akebono
switched on in Accessibility settings, once; typing needs Android 13. Gamepads are not supported. Android 11 is the minimum.

## Security

Host and viewer hold private keys that cannot be exported, and sign every connection. Media and input are encrypted end to end
(DTLS-SRTP); the relay carries only ciphertext. While someone is connected the device shows a notification and, with touch enabled, a red frame.

Two things to know: the server delivers the viewer page, so you must trust whoever runs it not to alter that page; and the STUN
servers (`AKEBONO_STUN`, by default Cloudflare's and Google's) see both ends' IP addresses, never the content.

## Build

- Server: `cd server && go test ./... && go build`. Settings are the `AKEBONO_*` variables in `server/main.go`.
- Host app: `cd host && gradle :app:assembleDebug`. Point it at your server with `-Pakebono.server=https://example.org`.

Apache-2.0. See `LICENSE` and `NOTICE`.
