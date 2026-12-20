#!/bin/sh
# Host tests: Rust proxy chain, then the Robolectric suite (backup round-trips,
# cookie-per-site logic, proxy switch) which also renders the screens to
# app/build/shots/*.png in light and dark mode.
set -e
cd "$(dirname "$0")"
rust_log="${TMPDIR:-/tmp}/prismacore-test.log"
(cd core && cargo test > "$rust_log" 2>&1) || status=1
grep -E "^test |test result|panicked|assertion|left:|right:" "$rust_log" || true
# The page script (WebRTC removal, frames, fingerprint noise), if Node is here to run it.
if command -v node >/dev/null 2>&1; then node tools/guard_test.js || status=1; fi
# The script that shows pages the proxy's time zone, against real clocks in those zones (about two minutes).
if command -v node >/dev/null 2>&1; then node tools/tz_shim_test.js || status=1; fi
# The same core as a library for this machine, so the stress tests can drive it through JNI.
(cd core && cargo build --release 2>&1 | tail -1)
export PRISMACORE_HOST_DIR="${CARGO_TARGET_DIR:-$PWD/core/target}/release"
echo "sdk.dir=$ANDROID_HOME" > local.properties
"${GRADLE:-gradle}" --no-daemon -q :app:testDebugUnitTest "$@" || status=$?
grep -hoE '<testsuite [^>]*failures="[0-9]+" errors="[0-9]+"|<testcase name="[^"]*"|<failure message="[^"]{0,400}' \
    app/build/test-results/testDebugUnitTest/*.xml
# The scripts that fetch a download inside the page, as the Kotlin code builds them (written out by DownloadTest).
if command -v node >/dev/null 2>&1; then node tools/download_js_test.js || status=1; fi
# The 2FA export, opened with a real archive program (written out by TwoFactorTest).
sh tools/zip_check.sh || status=1
# Timings and counts printed by the stress tests.
grep -ho "STRESS [^<]*" app/build/test-results/testDebugUnitTest/*.xml || true
exit "${status:-0}"
