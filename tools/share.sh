# Sourced on the desktop: turns the installed app on and answers Android's screen sharing question.
# "am start -W" can wait forever, so it is not used.
until_ok() { for _ in 1 2 3 4 5; do timeout 8 "$@" >/dev/null 2>&1 && return; sleep .3; done; echo "gave up on: $*" >&2; exit 1; }
adb shell am start -n com.lkjsxc.akebono/.MainActivity >/dev/null; sleep .7
sleep .3; tools/press 'Turn on' 2>/dev/null
until_ok tools/press 'Share the screen'
until_ok tools/tap 'Share screen'
until_ok adb shell 'dumpsys media_projection | grep -q com.lkjsxc.akebono'
adb shell input keyevent HOME # A viewer cannot touch akebono itself.
tools/press --link | sed "s/\.[^.]*$//" > $R/host-url
