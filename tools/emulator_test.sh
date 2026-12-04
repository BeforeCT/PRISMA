#!/bin/sh
# Functional test on a rooted emulator (adb root must work).
# Run from the repo root with the SOCKS5 test server listening on the host:
#   python tools/socks5_test_server.py 1080 user secret > /tmp/socks.log &
# Screenshots go to shots/. WAIT is the page-load wait in seconds.
set -u
PKG=app.lite.container
DB=/data/data/$PKG/databases/lite.db
WAIT=${WAIT:-120}
mkdir -p shots

adb install -r dist/app-x86_64-release.apk | tail -1
adb shell dumpsys webviewupdate | grep "Current WebView package"
adb root >/dev/null; sleep 5

# First start creates the database; then seed 1000 profiles.
adb shell am start -W -n $PKG/.MainActivity | grep TotalTime
sleep 5
adb shell am force-stop $PKG
if [ "$(adb shell "sqlite3 $DB 'select count(*) from profiles'" | tr -d '\r')" = "0" ]; then
    python tools/emulator_seed.py /tmp/seed.sql
    adb push /tmp/seed.sql /data/local/tmp/seed.sql >/dev/null
    adb shell "sqlite3 $DB < /data/local/tmp/seed.sql"
fi
adb shell "sqlite3 $DB 'select count(*) from profiles'"

echo "== list with 1000 profiles"
adb shell am start -W -n $PKG/.MainActivity | grep TotalTime
sleep 15
adb exec-out screencap -p > shots/02-list-1000.png
adb shell dumpsys meminfo $PKG | grep "TOTAL PSS"

open_profile() { # id, screenshot name
    : > /tmp/socks.log
    adb shell am start -n $PKG/.BrowserActivity --el id "$1" >/dev/null
    sleep "$WAIT"
    adb exec-out screencap -p > "shots/$2.png"
    echo "pid=$(adb shell pidof $PKG)"
    echo "proxy log:"; sort /tmp/socks.log | uniq -c | head -10
    adb shell dumpsys meminfo $PKG | grep "TOTAL PSS"
    adb shell input keyevent 4; sleep 2; adb shell input keyevent 4; sleep 8
}

echo "== profile 1: SOCKS5 with password"
open_profile 1 03-socks5-auth
echo "== profile 2: wrong password (must not load)"
open_profile 2 04-wrong-password
echo "== profile 3: no proxy (proxy log must stay empty)"
open_profile 3 05-direct

echo "== stored state"
adb shell "sqlite3 $DB 'select pid, count(*) from hosts group by pid; select pid, pending, length(json) from jar'"
adb shell "ls /data/data/$PKG/app_webview/ 2>/dev/null"
adb logcat -d | grep -E "AndroidRuntime.*(FATAL|$PKG)|Fatal signal.*lite" | tail -10
