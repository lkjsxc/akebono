# Sourced on the desktop: pairs a fresh browser profile with the emulator.
# Needs akebono on, sharing and on screen. Leaves the host's address in $R/host-url.
adb shell am start -n com.lkjsxc.akebono/.MainActivity >/dev/null; sleep 1
adb shell input tap 540 "${PAIR_Y:-1165}"; sleep 1.2
tools/tap 'Send link'; sleep 2
adb shell uiautomator dump /sdcard/u.xml >/dev/null
LINK=$(adb exec-out cat /sdcard/u.xml | grep -oE 'https?://[a-z0-9.:]+/#[a-z2-7]{26}\.[A-Za-z0-9_-]+' | head -1 | sed 's/10\.0\.2\.2/127.0.0.1/')
echo "link length ${#LINK}"; echo "${LINK%.*}" > $R/host-url
adb exec-out screencap -p > $R/p-link.png
adb shell input keyevent BACK; sleep .7
