# Working on akebono

- `host/` Android app (Kotlin). `host/.../media/` is capture and sound; interface code does not reach into it.
- `ios/` iOS app (Swift), a port of `host/` without touch, typing and Moonlight. Files have the names of their Kotlin counterparts; keep the two alike. `Capture.swift` is
  the only part that needs a real device.
- `web/` viewer, plain modules, no build step, any static host. `relays.js` finds the device, `link.js` is the connection, `app.js` the interface,
  `words.js` all text (English, Japanese).
- `relay/` Go: an optional TURN relay that people can run themselves. It must never be able to read a session.
- Both ends build the same strings: `Protocol.kt` and `link.js` what they sign, `Room.kt` and `relays.js` topics and seals, `OwnRelay.kt` and `relay.go`
  relay passwords. The iOS app builds all of them too. Change them together; the unit tests on each side share vectors.
- The list of Nostr relays is in `relays.js`, `build.gradle.kts` and `Relays.swift`. Installed apps keep theirs: add at the end, remove late.
- Never commit secrets, private addresses or host names. This repository is public.
- Do not copy GPL code (Sunshine, Moonlight).

Checks: `node --test tools/*.test.mjs`; `go vet ./... && go test ./...` in `relay/`; `gradle :app:testDebugUnitTest :app:assembleDebug` in `host/`.
End to end on an emulator, through `tools/desktop` (needs `AKEBONO_BUILD_HOST`): source `tools/install.sh`, run `tools/serve.sh`, then
`tools/try.mjs` (touch, typing, sound, turning) and `tools/life.mjs` (message relay restart, network loss, lock, removal, pairing), each about a minute.
`tools/ice.mjs` shows why a connection does not form. The relay must be tested with `?path=relay`: that is the only path where both ends need it. Set it first: `PressReceiver` with `--es relay ADDRESS --es secret SECRET`.
`BROWSER=firefox` or `webkit` runs any of these tools in that browser (`tools/browser.mjs`); each needs its own PROFILE folder and pairing. They are muted.
Without `XDG_RUNTIME_DIR` Firefox finds no sound device and its sound check hangs. Playwright's WebKit on Linux needs GStreamer's "good" plugins.
Those use a message relay of their own (`tools/relay.mjs`). With `RELAYS=public` for `install.sh` the public ones are used.
Behind a TLS proxy the picture relay sees every client as loopback; Firefox refuses a relay that says so (`relay/limit.go`).
Delay: open `DelayActivity` with adb, then `view.mjs URL PROFILE OUT measure 60`.
Press akebono's own buttons with `tools/press`, Android's with `tools/tap`: its `uiautomator dump` suspends accessibility services for a moment,
which changes akebono's screen and stops its touch input. Viewers cannot touch or type while `MainActivity` is in front: press Home first.
Judder: `tools/pace.mjs URL PROFILE` with `GameActivity` in front reads no pixels, which would itself delay pictures. Runs differ widely: compare in turns, twice.
Games: `tools/game.mjs URL PROFILE OUT` shows a detailed moving scene (`GameActivity`) and reports delay, frames, size, bitrate and quality against the source.
An emulator has no hardware encoder: `adb shell run-as com.lkjsxc.akebono touch files/soft` puts Android's software one in its place and treats the network as one
at home. Run it with `-gpu host` and 8 cores, or its own load is what you measure; at full size the software encoder alone takes about 40 ms.
Android's software encoder knows H.264 Baseline and Main, not High. Its H.265 encoder stops at 512 pixels: write `H265 H264` into `files/soft`, set
`wm size 232x512`, and run with `HEADED=1` on a display, because Chromium offers H.265 only with a graphics chip. Other work on the machine doubles the
encoder's time, so compare versions in turns and look at `uptime` first.
At full size the software encoder hides how even pictures are: `wm size 540x1200` and `wm density 210`. For a screen of 120 Hz start the emulator with
`-no-snapshot -vsync-rate 120` and set `peak_refresh_rate` and `min_refresh_rate` (`settings put system`) to 120.
"What is slow?" (`web/flow.js`, numbers from `Speed.kt`): `tools/speed.mjs` slows each part in turn and prints the verdict. iOS does not report its side yet.
A narrow direct line: `NARROW=40 SWING=8 LAN=<this machine's address>` before `tools/game.mjs` gives 40 Mbit/s and 8 for 2 of every 6 seconds (`tools/narrow.mjs`);
`HOLD=25` stops it for up to 25 ms, two or three times a second, as Wi-Fi does.
A picture of the screen may be read only after Android has painted it (`Painted`): the encoder's graphics context does not wait for that by itself, and reads
the picture two to four earlier. An emulator never shows this. Found in a recording of a real game: scenery that moves evenly goes back for one picture.
A picture of the screen may be given back only after the graphics chip has read it (`Settled` in `PromptEncoders.kt`, `SurfaceSink`): Android paints the next
one into the same memory. An emulator paints and reads in one queue and so never shows the damage. It shows the early return: `echo 2 > files/late` (with `run-as`)
gives the chip work, and `tools/game.mjs` then reports `unread` (0.6: 184 of 950, must be 0) beside `backMs`, the steps back in time that the viewer saw.
`echo 1 > files/between` makes the software encoder send pictures out of their order. The app must notice, reconnect the viewer and go on with H.264 Baseline.
Reading the screen with `uiautomator` moves akebono's own page: switch its accessibility service off first. `am force-stop` switches it off too.
iOS: there is no Mac here with Xcode, so `.github/workflows/ios.yml` builds and tests on pushes to the branch `ios`. Its job `viewer` runs `tools/ios.mjs` with the app built for the
Mac itself and `MadeUpScreen` in the place of `Capture`; a debug build says each step on stderr (`trace`). The simulator has no ScreenCaptureKit and keeps GitHub's three cores busy for
more than ten minutes after its start: use it for pictures only (`AKEBONO_SHOW=pair`, `relay` or a setting's name opens that sheet), and never `xcodebuild test`, which froze the machine.
On iOS a running capture cannot be changed (`updateConfiguration` is not there), and each picture says how it lies (`videoOrientation`).
