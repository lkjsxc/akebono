# Sourced on the desktop: builds the debug app for the page at $PAGE and the message relays $RELAYS, by default tools/serve.sh on the emulator's
# host, installs it and shares the screen. For the public relays: PAGE=http://127.0.0.1:8080/ RELAYS=public.
# A failed build ends the calling script, so nothing is ever tested against the previous app.
: "${PORT:=8080}"
: "${PAGE:=http://10.0.2.2:$PORT/?relays=ws://localhost:$PORT}"
: "${RELAYS:=ws://10.0.2.2:$PORT}"
relays=-Pakebono.relays=$RELAYS
[ "$RELAYS" = public ] && relays=
nice gradle -q -p host --console=plain :app:assembleDebug -Pakebono.page="$PAGE" $relays -Pakebono.abi=x86_64 > $R/gradle.log 2>&1 ||
  { grep -E '^e:|went wrong|error' -A2 $R/gradle.log | head -30; exit 1; }
timeout 40 adb install --no-streaming -r host/app/build/outputs/apk/debug/app-debug.apk | tail -1
. tools/share.sh
