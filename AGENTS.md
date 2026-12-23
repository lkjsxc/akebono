# Working on akebono

- `host/` Android app (Kotlin). `host/.../media/` is capture and sound; interface code does not reach into it.
- `server/` Go: serves `server/web/`, introduces viewers to hosts, relays. It must never be able to read a session.
- `server/web/` viewer, plain modules, no build step. `link.js` is the connection, `app.js` the interface, `words.js` all text (English, Japanese).
- `Protocol.kt` and `link.js` build the same signed strings, and `Protocol.hostId`, `link.js` and `hub.go` the same host address. Change them together.
- Never commit secrets, private addresses or host names. This repository is public.
- Do not copy GPL code (Sunshine, Moonlight).

Checks: `go vet ./... && go test ./...` in `server/`; `gradle :app:testDebugUnitTest :app:assembleDebug` in `host/`.
End to end on an emulator: `tools/desktop`, `tools/pair.sh`, `tools/view.mjs`. Delay: open `DelayActivity` with adb, then `view.mjs URL PROFILE OUT measure 60`.
`uiautomator dump` suspends accessibility services while it runs, so touch input is briefly off after `tools/tap`.
