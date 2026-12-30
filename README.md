# akebono

View and control your Android device from a web browser on any network. The Android device acts as the host, and no root access is required.

An iPhone or iPad with iOS 27 can be the host too, to watch only: see [iPhone and iPad](#iphone-and-ipad).

[Demo video](https://youtu.be/kSbgBnJQ3js): a browser in Canada controlling an Android emulator in Japan (42 seconds, no audio).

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

The table was measured with version 0.3, which used a server of ours. Since 0.5 there is none. Its first runs from overseas, one per browser, direct, 60
touches each, all seen, over longer routes (170 to 180 ms round trip): Chromium 270 ms median and 298 ms worst, Firefox 238 and 255, WebKit 235 and 301.
One earlier Firefox run did not get a direct connection at all.

## How it connects

There is no akebono server. The viewer is a plain web page, and the app and the page find each other through public [Nostr](https://nostr.com)
relays, which pass on a few short sealed messages. Then the two connect directly, and picture, sound and input go straight between them.

A direct connection forms between many networks but not between all; two mobile networks are the hardest. For those cases you can set up your own
relay in the app, under "Relay". It is used only when nothing else works, and carries only ciphertext. Either

- the ID and API token of a [Cloudflare TURN key](https://developers.cloudflare.com/realtime/turn/) (free for the first 1,000 GB a month when this
  was written; this path has not been tried yet), or
- the address and shared secret of a TURN server on a machine with a public address: [coturn](https://github.com/coturn/coturn) with
  `use-auth-secret`, or the small one in `relay/`: `cd relay && go build && AKEBONO_RELAY_SECRET_FILE=secret.txt ./relay`, port 3478 over UDP and TCP.

## Install

You need a device with Android 11 or newer and a computer with a current Chrome, Edge or Firefox.

1. On the device, download the APK from the [latest release](https://github.com/lkjsxc/akebono/releases/latest) and open it. Android asks you to
   allow installing from your browser, because the app is not in a store.
2. Open akebono: "Turn on", then "Share screen". For touch and typing, press "Open settings" and switch akebono on. Android may first refuse this for
   an app from outside a store: allow it in the app's info page, under the three dots, "Allow restricted settings".
3. Press "Pair browser", then "Share link", and open the link on the computer. Press "Allow" on the device.

From then on, <https://lkjsxc.github.io/akebono/> in that browser opens the device whenever it is shared.

## iPhone and iPad

**Test version for iOS or iPadOS 27.** On one iPhone with iOS 27.3.1, 0.6.12 opened through AltStore but the system screen picker never appeared.
The broadcast extension in 0.6.13 still needs a device test.

It is designed to share the whole screen and the sound with paired browsers. They can watch, not touch or type: iOS allows no app to do that. Protected video probably
stays black. iOS asks each time you start sharing. While nothing is shared, viewers reach the device only with akebono open, because iOS stops
apps in the background.

It is not in the App Store. [AltStore Classic](https://altstore.io) signs the `.ipa` with your free Apple ID. Refresh it there within seven days.
The app and its broadcast extension use two of the ten App IDs available per week. [SideStore](https://sidestore.io) is untested with akebono.

1. Install AltStore Classic by its own instructions, and turn on Developer Mode on the device (Settings, Privacy & Security).
2. Download `akebono-ios-….ipa` from the [releases](https://github.com/lkjsxc/akebono/releases) (marked "Pre-release") and open it in AltStore. Choose **Keep App Extensions**.
3. In akebono, tap "Turn on", then "Share screen" and choose the whole screen. If no sheet appears, wait five seconds, tap the round broadcast button,
   select akebono and tap "Start Broadcast". Allow the local network when iOS asks, or a direct connection at home may fail.
4. "Pair browser", then "Share link". Open the link on the computer and press "Allow" on the device.

What has been tested, on a Mac with a made-up picture in place of the screen: pairing, connecting, picture, sound, a turned screen, and connecting again
without the link, with Chrome. Not tested: capturing the screen itself, other apps in front, speed, heat, battery, and Safari as the viewer.

## Playing games on a large screen

Open the viewer on the computer at the big screen and press the full screen button: only the picture stays. Keep device and computer on the same
network, the computer by cable if you can; the viewer should say "Direct". The picture is then sent at the device's full resolution, up to 60 times a second.
The bitrate starts at 12 Mbit/s, rises to at most 50 while the picture gains from it, and falls when the network falls behind; on mobile data or
through a relay it stays at 12 or less. Bitrate, resolution, frame rate, buffer and codec can be set under "Video" in the app, all
but the codec also as exact numbers.

"Hide" puts the buttons beside the picture away, also for the next time, and leaves nothing in their place. Move the pointer to the right edge (the bottom edge in an
upright window) or press F2, and they come back for a moment. On a touch screen, tap beside the picture, or tap with three fingers; those three touches also reach the
device. "Keep open" makes the buttons stay again.

To see what holds a picture up, press "Stats" under the delay. It counts the pictures of each second on the device, on arrival and as shown, names
the slow part, and says when nothing arrived at all. It cannot tell the device's Wi-Fi from the computer's.

The picture is H.265 where the device encodes and the browser decodes it in hardware, and H.264 otherwise. Encoded on a desktop's graphics chip at
30 Mbit/s, the scene below came closer to its source by 3.3 dB (PSNR) with H.265 than with the H.264 Baseline that 0.5 sent.

The viewer shows each picture the moment it comes. If motion looks uneven, "Buffer" under "Video" in the app makes it keep pictures for a while and show them
on the beat on which they were taken (Chromium browsers, such as Chrome and Edge). `?hold=40` in the viewer's address does the same for
one browser. On an emulator at 60 pictures a second, with the encoder slowed down on purpose, pictures more than 12 ms off the beat were 48 in 100 without a wait,
18 with 10 ms, 22 with 20, 16 with 30 and 13 with 40 (means of five runs, two of them with stalls like those of Wi-Fi; runs differ widely). The delay from screen to screen rose from 50 ms to between 66 and
99 in one run each: the browser keeps pictures longer than it is asked to.
The number beside the picture is the delay from capture to decoded picture; browsers that cannot tell show the round trip instead. "Copy all measurements"
under "Last connection" in the app says for each second how evenly pictures were taken, sent and shown.

On an Android 17 emulator with a detailed, scrolling scene at 2400 × 1080, browser on the same machine, it took about 85 ms from the device's screen to
the browser's (seven runs, medians 71 to 90 ms, 24 December 2026). About 40 ms of that is the emulator's software encoder; a phone encodes in hardware, which nobody has measured yet.

## Build it yourself

You need a computer with Node.js 22, JDK 21, Gradle 9.9 and the Android SDK (`ANDROID_HOME` set, licences accepted), and a
device with USB debugging on, connected by USB.

```sh
git clone https://github.com/lkjsxc/akebono && cd akebono
node tools/relay.mjs 8080 &                                                     # the viewer page, on this computer only
(cd host && gradle :app:installDebug -Pakebono.page=http://localhost:8080/)     # the app
```

Then go on from step 2, with the browser **on that computer**. An app from a release must be uninstalled first, because its signature differs.

To use other computers, put `web/` on any static host with `https://` (`.github/workflows/pages.yml` does so on GitHub Pages) and build the app with
its address, ending in `/`. Browsers allow the keys akebono uses only there or on `localhost`.

## Required Android permissions

Sharing the screen needs your approval on the device, again after a restart or a screen lock. Touch and typing need akebono
switched on in Accessibility settings, once; typing needs Android 13. Gamepads are not supported. Android 11 is the minimum.

## Moonlight

The [Moonlight](https://moonlight-stream.org) apps can connect too, from the same network only. **That picture is not encrypted**, so it is off
until you allow it on the device. See [docs/moonlight.md](docs/moonlight.md).

## Security

This section is about viewers in a browser.

Only paired viewers can connect, and others only while a pairing link is out, for five minutes, once, and after you press Allow. Device and viewer hold
private keys that cannot be exported, and sign every connection. Media and input are encrypted end to end (DTLS-SRTP). While someone is
connected the device shows a notification and Android's own sign for a shared screen. With touch enabled, a red frame also appears for three seconds when
someone connects and whenever they touch or type; it does not stay, because it is part of the picture.

While akebono's own screens are open on the device, viewers cannot touch or type, so none of them can let another one in. Removing a viewer
ends its session at once.

What others can see or do:

- Whoever hosts the viewer page could alter it. On GitHub Pages that is GitHub and whoever can write to the repository. Pages of one account
  share an address, so another project's page there could use this one's keys.
- The Nostr relays see both ends' IP addresses, when they meet, and sealed messages. They cannot read them, and nothing is believed because a relay says
  so. They are run by volunteers and can fail or refuse; the app keeps three of six connected.
- The STUN servers (Cloudflare's and Google's) see both ends' IP addresses, never the content.
- The pairing link also seals the later meetings of that viewer. Someone who has kept a copy could read the addresses exchanged then, but not connect,
  see or control anything.

## Build

- Viewer page: `web/`, no build step. `node --test tools/*.test.mjs`.
- App: `cd host && gradle :app:testDebugUnitTest :app:assembleDebug`. `-Pakebono.page=` sets the page and `-Pakebono.relays=` the Nostr relays, which must be among
  those in `web/relays.js`. For `:app:assembleRelease`, name your key (alias `akebono`) in `AKEBONO_KEYSTORE` and its password in `AKEBONO_KEYSTORE_PASSWORD`.
- iOS app: `ios/akebono.xcodeproj` with Xcode 27. `cd ios && swift test` for its tests. `.github/workflows/ios.yml` adds ad hoc signatures to the `.ipa` so AltStore can read the App Groups request before signing both targets.
- Optional relay: `cd relay && go test ./... && go build`. Settings are the `AKEBONO_*` variables in `relay/main.go`.

Apache-2.0. See `LICENSE` and `NOTICE`.
