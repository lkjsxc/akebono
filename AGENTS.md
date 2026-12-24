# Working on akebono

- `host/` Android app (Kotlin). `host/.../media/` is capture and sound; interface code does not reach into it.
- `server/` Go: serves `server/web/`, introduces viewers to hosts, relays. It must never be able to read a session.
- `server/web/` viewer, plain modules, no build step. `link.js` is the connection, `app.js` the interface, `words.js` all text (English, Japanese).
- `Protocol.kt` and `link.js` build the same signed strings, and `Protocol.hostId`, `link.js` and `hub.go` the same host address. `link.js` and
  `hub.go` share the viewer's proof to the server. Change them together.
- Never commit secrets, private addresses or host names. This repository is public.
- Do not copy GPL code (Sunshine, Moonlight).

Checks: `go vet ./... && go test ./...` in `server/`; `gradle :app:testDebugUnitTest :app:assembleDebug` in `host/`.
End to end on an emulator, through `tools/desktop` (needs `AKEBONO_BUILD_HOST`): source `tools/install.sh`, run `tools/serve.sh`, then
`tools/try.mjs` (touch, typing, sound, turning) and `tools/life.mjs` (server restart, network loss, lock, removal, pairing), each about a minute.
`tools/ice.mjs` shows why a connection does not form. The relay must be tested with `?path=relay`: that is the only path where both ends need it.
`BROWSER=firefox` or `webkit` runs any of these tools in that browser (`tools/browser.mjs`); each needs its own PROFILE folder and pairing. They are muted.
Without `XDG_RUNTIME_DIR` Firefox finds no sound device and its sound check hangs. Playwright's WebKit on Linux needs GStreamer's "good" plugins.
Behind a TLS proxy the relay sees every client as loopback; Firefox refuses a relay that says so (`server/limit.go`). A local test does not show such things:
also try `?path=relay` against a deployed server.
Delay: open `DelayActivity` with adb, then `view.mjs URL PROFILE OUT measure 60`.
Press akebono's own buttons with `tools/press`, Android's with `tools/tap`: its `uiautomator dump` suspends accessibility services for a moment,
which changes akebono's screen and stops its touch input. Viewers cannot touch or type while `MainActivity` is in front: press Home first.
Games: `tools/game.mjs URL PROFILE OUT` shows a detailed moving scene (`GameActivity`) and reports delay, frames, size, bitrate and quality against the source.
An emulator has no hardware encoder: `adb shell run-as com.lkjsxc.akebono touch files/soft` puts Android's software one in its place and treats the network as one
at home. Run it with `-gpu host` and 8 cores, or its own load is what you measure; at full size the software encoder alone takes about 40 ms.
