#!/bin/bash
# compare.sh BEFORE SIZE OUT: on a GitHub runner, measures the commit BEFORE and this one in turns with game.mjs, on one emulator with a screen of SIZE.
# ROUNDS (2) turns, each on both. The runner is thrown away afterwards; this script is not meant for a machine you keep.
set -uo pipefail
before=$1 size=$2 out=$PWD/$3
mkdir -p "$out"
apks=$(mktemp -d)
export ANDROID_SERIAL=emulator-5554 R=$out PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
image='system-images;android-36;google_apis;x86_64'
sudo chmod 666 /dev/kvm
build() {
  gradle -q -p "$1/host" --console=plain :app:assembleDebug -Pakebono.page='http://10.0.2.2:8080/?relays=ws://localhost:8080' \
    -Pakebono.relays=ws://10.0.2.2:8080 -Pakebono.abi=x86_64 > "$out/gradle-$2.log" 2>&1 || { tail -40 "$out/gradle-$2.log"; return 1; }
  cp "$1/host/app/build/outputs/apk/debug/app-debug.apk" "$apks/$2.apk"
}
git worktree add -q ../before "$before"
yes | sdkmanager --licenses > /dev/null 2>&1
( sdkmanager "$image" emulator platform-tools > "$out/sdk.log" 2>&1 ) & sdk=$!
( npm install --silent --no-save --no-package-lock playwright && npx playwright install --with-deps chromium && sudo apt-get install -y -q ffmpeg ) > "$out/npm.log" 2>&1 & npm=$!
build . after || exit 1
build ../before before || exit 1
wait $sdk || { tail "$out/sdk.log"; exit 1; }
wait $npm || { tail "$out/npm.log"; exit 1; }

export PLAYWRIGHT=$PWD/node_modules/playwright
echo no | avdmanager create avd -n t -k "$image" -d pixel_6 > "$out/avd.log" 2>&1 || exit 1
sed -i '/^hw.lcd\|^skin\|^hw.gpu\|^hw.initialOrientation/d' ~/.android/avd/t.avd/config.ini
printf 'hw.lcd.width=%s\nhw.lcd.height=%s\nhw.lcd.density=%s\nhw.gpu.enabled=yes\n' "${size%x*}" "${size#*x}" $((${size%x*} * 4 / 10)) >> ~/.android/avd/t.avd/config.ini
nohup emulator -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -cores 4 -memory 4096 > "$out/emulator.log" 2>&1 &
adb wait-for-device
for _ in $(seq 150); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
echo "started after ${SECONDS}s"
adb shell 'settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; svc power stayon true; wm dismiss-keyguard'
nohup node tools/relay.mjs 8080 > "$out/relay.log" 2>&1 &
sleep 20 # What a device does after its first start has to end first.

app=com.lkjsxc.akebono
use() {
  adb shell am force-stop $app 2>/dev/null
  adb install --no-streaming -r "$apks/$1.apk" | tail -1
  adb shell "pm grant $app android.permission.POST_NOTIFICATIONS; pm grant $app android.permission.RECORD_AUDIO
    run-as $app mkdir -p files; run-as $app touch files/soft
    settings put secure enabled_accessibility_services $app/.ControlService; settings put secure accessibility_enabled 1"
  ( . tools/share.sh )
}
pair() {
  link=$(tools/press --link)
  timeout 70 node tools/view.mjs "$link" "$out/profile" "$out/pair" > "$out/pair.json" & viewer=$!
  for _ in $(seq 25); do sleep 1; adb shell am start -n $app/.MainActivity > /dev/null; tools/press Allow 2>/dev/null && break; done
  wait $viewer; cat "$out/pair.json"
  adb shell input keyevent HOME
}
use before; pair
status=0
for round in $(seq "${ROUNDS:-2}"); do
  for version in before after; do
    [ "$round$version" = 1before ] || use $version
    adb logcat -c
    SETTLE=${SETTLE:-5} timeout 150 node tools/game.mjs "$(cat "$out/host-url")" "$out/profile" "$out/$version-$round" 12 10 3 > "$out/$version-$round.json" || status=1
    echo "$version $round $(cat "$out/$version-$round.json")"
    adb logcat -d | grep -iE 'akebono|c2.android.avc|HardwareVideoEncoder' | grep -vE '10\.0|candidate' | head -400 > "$out/$version-$round.log"
    grep -hoE 'Encoder (takes|refuses)[^"]*' "$out/$version-$round.log" | sort | uniq -c
  done
done
rm -rf "$out/profile" "$out/host-url"
exit $status
