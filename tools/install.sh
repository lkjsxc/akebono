# Sourced on the desktop: builds the debug app for $SERVER, by default the one on the emulator's host, installs it and shares the screen.
# A failed build ends the calling script, so nothing is ever tested against the previous app.
nice gradle -q -p host --console=plain :app:assembleDebug -Pakebono.server="${SERVER:-http://10.0.2.2:8080}" -Pakebono.abi=x86_64 > $R/gradle.log 2>&1 ||
  { grep -E '^e:|went wrong|error' -A2 $R/gradle.log | head -30; exit 1; }
timeout 40 adb install --no-streaming -r host/app/build/outputs/apk/debug/app-debug.apk | tail -1
. tools/share.sh
