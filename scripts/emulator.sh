#!/usr/bin/env bash
# Builds, tests and looks at M³ on a local emulator. It never talks to a real phone.
set -euo pipefail

project_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
# The physical path, so worktrees can link to one toolchain and share its Gradle daemon.
toolchain_dir=$(cd -- "$project_dir/.android-dev" && pwd -P)
export ANDROID_HOME="$toolchain_dir/sdk" ANDROID_SDK_ROOT="$toolchain_dir/sdk"
export GRADLE_USER_HOME="$toolchain_dir/gradle-cache"
export ANDROID_USER_HOME="$toolchain_dir/avd-user" ANDROID_AVD_HOME="$toolchain_dir/avd"
port=5580
serial="emulator-$port"
avd=m3_demo
image_dir=system-images/android-35/default/x86_64
image_file=x86_64-35_r02.zip
image_sha1=2d857d170c0d1b827149565da34b3383e5306f7f
package=dev.m3.tracker
shots="$toolchain_dir/shots"
apk="$project_dir/app/build/outputs/apk/debug/app-debug.apk"
test_apk="$project_dir/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"

device() { "$ANDROID_HOME/platform-tools/adb" -s "$serial" "$@"; }

# One build at a time: two at once can use up the memory of a small laptop.
gradle() {
    flock "$toolchain_dir/build.lock" env -u ANDROID_USER_HOME "$toolchain_dir/gradle-8.9/bin/gradle" --project-dir "$project_dir" \
        --offline --console=plain --warn "$@"
}

only_emulator() {
    [[ "$(device shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" == 1 ||
       "$(device shell getprop ro.boot.qemu 2>/dev/null | tr -d '\r')" == 1 ]] ||
        { echo "$serial is not a running emulator. Run: bash scripts/emulator.sh start" >&2; exit 1; }
}

case "${1:-}" in
setup)
    mkdir -p "$ANDROID_USER_HOME" "$ANDROID_AVD_HOME/$avd.avd" "$toolchain_dir/dl"
    [[ -x "$ANDROID_HOME/emulator/emulator" ]] ||
        (yes || true) | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" emulator >/dev/null
    if [[ ! -f "$ANDROID_HOME/$image_dir/system.img" ]]; then
        # sdkmanager can hang on a download this large, and curl can resume.
        archive="$toolchain_dir/dl/$image_file"
        valid() { printf '%s  %s\n' "$image_sha1" "$archive" | sha1sum --check --status 2>/dev/null; }
        valid || curl -fsS -C - --retry 30 --retry-all-errors --retry-delay 2 --speed-limit 20000 --speed-time 20 \
            -o "$archive" "https://dl.google.com/android/repository/sys-img/android/$image_file"
        valid
        mkdir -p "$ANDROID_HOME/${image_dir%/*}"
        unzip -qo "$archive" -d "$ANDROID_HOME/${image_dir%/*}"
        rm -- "$archive"
    fi
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$ANDROID_AVD_HOME/$avd.avd" > "$ANDROID_AVD_HOME/$avd.ini"
    cat > "$ANDROID_AVD_HOME/$avd.avd/config.ini" <<CONFIG
AvdId=$avd
PlayStore.enabled=false
abi.type=x86_64
avd.ini.encoding=UTF-8
disk.dataPartition.size=3G
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader
hw.keyboard=yes
hw.lcd.density=420
hw.lcd.height=2400
hw.lcd.width=1080
hw.ramSize=1664
image.sysdir.1=$image_dir/
tag.id=default
target=android-35
CONFIG
    ;;
start) # Stays in the foreground; run it in the background.
    exec "$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot \
        -gpu swiftshader -memory 1664 -cores 2
    ;;
wait)
    for _ in {1..150}; do
        [[ "$(device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && { only_emulator; echo booted; exit 0; }
        sleep 2
    done
    echo "The emulator did not start." >&2; exit 1
    ;;
compile) # Checks that the app and its tests compile, without packaging them.
    gradle :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin
    ;;
build)
    gradle :app:assembleDebug :app:assembleDebugAndroidTest
    ;;
install)
    only_emulator
    device install -r "$apk"
    for permission in RECEIVE_SMS POST_NOTIFICATIONS CAMERA; do
        device shell pm grant "$package" "android.permission.$permission"
    done
    device shell appops set "$package" SYSTEM_ALERT_WINDOW allow
    ;;
test) # Uses its own test databases, so seeded data stays.
    only_emulator
    device install -r "$apk" >/dev/null
    device install -r -t "$test_apk" >/dev/null
    result=$(device shell am instrument -w -r "$package.test/$package.LedgerUpgradeTest" | tr -d '\r')
    echo "$result"
    grep -q 'INSTRUMENTATION_CODE: -1' <<<"$result"
    ;;
seed)
    only_emulator
    python3 "$project_dir/scripts/seed-demo.py" "$ANDROID_HOME/platform-tools/adb" "$serial" "${2:-}"
    ;;
day) # day 2027-01-22: sets the emulator's date, to see a later part of a month. Seed the same day.
    only_emulator; device root >/dev/null; device wait-for-device
    device shell "settings put global auto_time 0; date $(date -d "$2 21:05" +%m%d%H%M%Y)" ;;
open)
    only_emulator
    device shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am start -W -n $package/.MainActivity" | grep -E 'Status|TotalTime'
    ;;
tap) # tap "Text on screen": taps the first element whose text or description matches.
    only_emulator
    point=
    for _ in 1 2 3 4 5; do # A moving screen can't be read, so try again.
        device shell "rm -f /sdcard/window.xml; uiautomator dump /sdcard/window.xml" >/dev/null 2>&1 || true
        point=$(device exec-out cat /sdcard/window.xml | python3 -c '
import re, sys, xml.etree.ElementTree as tree
want = sys.argv[1]
try: nodes = list(tree.fromstring(sys.stdin.read()).iter("node"))
except tree.ParseError: sys.exit()
def words(n): return [n.get("text", ""), n.get("content-desc", "")]
found = [n for n in nodes if want in words(n)] or [n for n in nodes if any(want in w for w in words(n))]
if found:
    a, b, c, d = map(int, re.findall(r"\d+", found[0].get("bounds")))
    print((a + c) // 2, (b + d) // 2)' "$2")
        [[ -n "$point" ]] && break
        sleep 1
    done
    [[ -n "$point" ]] || { echo "Not on screen: $2" >&2; exit 1; }
    device shell input tap $point
    sleep 1.5
    ;;
type)
    only_emulator; device shell input text "$(printf '%q' "${2// /%s}")"
    ;;
key)
    only_emulator; device shell input keyevent "$2"
    ;;
swipe) # Scrolls the page down.
    only_emulator; device shell input swipe 540 1700 540 700 300; sleep 1
    ;;
shot)
    only_emulator; mkdir -p "$shots"
    device exec-out screencap -p > "$shots/$2.png"; echo "$shots/$2.png"
    ;;
dark) only_emulator; device shell cmd uimode night "${2:-yes}" ;;
font) only_emulator; device shell settings put system font_scale "${2:-1.0}" ;;
sms) # sms AMOUNT "PAYEE" REFERENCE
    only_emulator
    device emu sms send VM-KOTAKB-S "Sent Rs.$2 from Kotak Bank AC X1234 to $3 on 01-01-27.UPI Ref $4. Not you, demo.in/x"
    ;;
log) only_emulator; device logcat -d -t 400 | grep -E "AndroidRuntime|FATAL|$package" | tail -40 ;;
stop) only_emulator; device emu kill ;;
*) echo "Usage: emulator.sh setup|start|wait|compile|build|install|test|seed|day|open|tap|type|key|swipe|shot|dark|font|sms|log|stop" >&2; exit 2 ;;
esac
