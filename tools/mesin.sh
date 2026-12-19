#!/bin/sh
# Everything needed to work on Prisma on a machine that has never seen it.
#
#   sh tools/mesin.sh alat      install the build tools under $HOME (skips what is there)
#   sh tools/mesin.sh periksa   compare this folder with GitHub and check the signing key
#   sh tools/mesin.sh pulihkan  make this folder equal to GitHub (the key files are kept)
#   sh tools/mesin.sh kirim "pesan"   copy this folder to the clone, commit and push
#
# These work on one branch: the one named in the file CABANG next to this folder's
# README, or main when there is no such file. PRISMA_BRANCH overrides both; for example
# `PRISMA_BRANCH=main sh tools/mesin.sh pulihkan` turns this folder back into main.
#
# `periksa`, `pulihkan` and `kirim` need GH_TOKEN in the environment (the repo is
# private). The token is never written to a file.
#
# After `alat`, load the tools into a shell with:  . $HOME/prisma-env.sh
set -eu

HERE=$(cd "$(dirname "$0")/.." && pwd)
CLONE=${PRISMA_CLONE:-$HOME/prisma-repo}
PREFIX=${PRISMA_TOOLS:-$HOME}
REPO=github.com/BeforeCT/PRISMA.git
# The branch this folder belongs to: PRISMA_BRANCH, or the one named in the file CABANG, or main.
# Experimental work carries a CABANG file, so it cannot be sent to main out of habit.
if [ -n "${PRISMA_BRANCH:-}" ]; then BRANCH=$PRISMA_BRANCH
elif [ -f "$HERE/CABANG" ]; then BRANCH=$(tr -d ' \n\r' < "$HERE/CABANG")
else BRANCH=main; fi
NDK=27.2.12479018
GRADLE_VERSION=8.10.2
KEY_SHA256=87d705d14fd060483b68afbb1f19189f4cca7e5ca6c74d961aad8e74fe16ae50
# What never travels between this folder and the repo: the signing key and build output.
SKIP="--exclude .git --exclude dist --exclude *.jks --exclude keystore.properties --exclude jniLibs --exclude build --exclude .gradle --exclude .kotlin --exclude local.properties"

say() { printf '%s\n' "$*"; }
hide() { sed 's/ghp_[A-Za-z0-9]*/***/g; s/github_pat_[A-Za-z0-9_]*/***/g'; }

alat() {
    mkdir -p "$PREFIX"
    if [ ! -x "$PREFIX/jdk17/bin/java" ]; then
        say "JDK 17..."
        curl -fsSL -o "$PREFIX/jdk.tgz" "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
        rm -rf "$PREFIX/jdk17" && mkdir "$PREFIX/jdk17"
        tar -xzf "$PREFIX/jdk.tgz" -C "$PREFIX/jdk17" --strip-components=1 && rm "$PREFIX/jdk.tgz"
    fi
    if [ ! -x "$PREFIX/gradle-$GRADLE_VERSION/bin/gradle" ]; then
        say "Gradle $GRADLE_VERSION..."
        curl -fsSL -o "$PREFIX/gradle.zip" "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
        (cd "$PREFIX" && python3 -m zipfile -e gradle.zip . && chmod +x "gradle-$GRADLE_VERSION/bin/gradle" && rm gradle.zip)
    fi
    SDK=$PREFIX/android-sdk
    if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
        say "Android command-line tools..."
        curl -fsSL -o "$PREFIX/cmdline.zip" "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
        rm -rf "$SDK/cmdline-tools" "$PREFIX/cmdline-unpack" && mkdir -p "$SDK/cmdline-tools" "$PREFIX/cmdline-unpack"
        (cd "$PREFIX/cmdline-unpack" && python3 -m zipfile -e ../cmdline.zip .)
        mv "$PREFIX/cmdline-unpack/cmdline-tools" "$SDK/cmdline-tools/latest"
        chmod +x "$SDK/cmdline-tools/latest/bin/"*
        rm -rf "$PREFIX/cmdline.zip" "$PREFIX/cmdline-unpack"
    fi
    export JAVA_HOME="$PREFIX/jdk17" PATH="$PREFIX/jdk17/bin:$PATH"
    if [ ! -d "$SDK/platforms/android-35" ] || [ ! -d "$SDK/build-tools/35.0.0" ] || [ ! -d "$SDK/ndk/$NDK" ]; then
        say "Android platform 35, build-tools 35.0.0, NDK $NDK (about 2 GB)..."
        yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses > /dev/null 2>&1 || true
        "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-35" "build-tools;35.0.0" "ndk;$NDK" > /dev/null
    fi
    if [ ! -x "$HOME/.cargo/bin/cargo" ]; then
        say "Rust..."
        curl -fsSL https://sh.rustup.rs | sh -s -- -y --profile minimal > /dev/null
    fi
    . "$HOME/.cargo/env"
    rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android > /dev/null 2>&1
    cargo ndk --version > /dev/null 2>&1 || { say "cargo-ndk..."; cargo install cargo-ndk --locked > /dev/null 2>&1; }
    cat > "$HOME/prisma-env.sh" <<EOF
. \$HOME/.cargo/env
export JAVA_HOME=$PREFIX/jdk17 PATH=$PREFIX/jdk17/bin:\$PATH
export ANDROID_HOME=$SDK ANDROID_NDK_HOME=$SDK/ndk/$NDK
export CARGO_TARGET_DIR=\$HOME/target GRADLE=$PREFIX/gradle-$GRADLE_VERSION/bin/gradle GRADLE_USER_HOME=\$HOME/.gradle
EOF
    say "alat: siap. Muat dengan:  . \$HOME/prisma-env.sh"
    "$PREFIX/jdk17/bin/java" -version 2>&1 | head -1
    "$PREFIX/gradle-$GRADLE_VERSION/bin/gradle" --version 2>/dev/null | grep "^Gradle"
    rustc --version
    cargo ndk --version 2>&1 | head -1
    ls "$SDK/platforms" "$SDK/build-tools" "$SDK/ndk" | tr '\n' ' '; say
}

clone() {
    : "${GH_TOKEN:?set GH_TOKEN (a GitHub token that can read and write BeforeCT/PRISMA)}"
    URL="https://x-access-token:$GH_TOKEN@$REPO"
    base
    if [ ! -d "$CLONE/.git" ]; then
        rm -rf "$CLONE"
        git clone -q "$URL" "$CLONE" 2>&1 | hide
        # The token is not kept in the clone's settings.
        git -C "$CLONE" remote set-url origin "https://$REPO"
    fi
    git -C "$CLONE" fetch -q "$URL" "$BASE" 2>&1 | hide
    git -C "$CLONE" reset -q --hard FETCH_HEAD
}

# What this folder's branch is built on: the branch itself, or main while it does not exist on GitHub yet.
base() {
    BASE=$BRANCH
    git ls-remote --exit-code --heads "https://x-access-token:$GH_TOKEN@$REPO" "$BRANCH" > /dev/null 2>&1 || BASE=main
}

key() {
    if [ ! -f "$HERE/prisma.jks" ] || [ ! -f "$HERE/keystore.properties" ]; then
        say "KUNCI: prisma.jks atau keystore.properties TIDAK ADA di folder ini."
        say "       Tanpa keduanya APK tidak bisa menimpa pemasangan yang ada. Salin dari cadangan pemilik."
        return 1
    fi
    if [ "$(sha256sum "$HERE/prisma.jks" | cut -d' ' -f1)" != "$KEY_SHA256" ]; then
        say "KUNCI: prisma.jks ada tetapi isinya BERBEDA dari kunci rilis. Jangan merilis dengan berkas ini."
        return 1
    fi
    say "kunci: utuh"
}

differences() {
    # shellcheck disable=SC2086
    rsync -rcn --delete --out-format='%n' $SKIP "$CLONE/" "$HERE/"
}

periksa() {
    clone
    say "cabang: $BRANCH"
    say "GitHub: $(git -C "$CLONE" log -1 --format='%h %s')"
    D=$(differences)
    if [ -z "$D" ]; then say "sumber: sama dengan GitHub"; else say "sumber: BERBEDA dari GitHub di $(printf '%s\n' "$D" | wc -l) berkas:"; printf '%s\n' "$D" | head -20; fi
    key || true
}

pulihkan() {
    clone
    # shellcheck disable=SC2086
    rsync -rc --delete $SKIP "$CLONE/" "$HERE/"
    rm -rf "$HERE/app/build" "$HERE/app/src/main/jniLibs" "$HERE/dist" "$HERE/.gradle" "$HERE/.kotlin" "$HERE/build" "$HERE/local.properties"
    say "pulih ke: $(git -C "$CLONE" log -1 --format='%h %s')"
    [ -z "$(differences)" ] && say "sumber: sama dengan GitHub"
    key || true
}

kirim() {
    MSG=${1:?kirim needs a commit message}
    : "${GH_TOKEN:?set GH_TOKEN}"
    [ -d "$CLONE/.git" ] || clone
    # Never send work based on a stale folder: the repo must not be ahead of what this folder started from.
    base
    git -C "$CLONE" fetch -q "https://x-access-token:$GH_TOKEN@$REPO" "$BASE" 2>&1 | hide
    if [ "$(git -C "$CLONE" rev-parse HEAD)" != "$(git -C "$CLONE" rev-parse FETCH_HEAD)" ]; then
        say "kirim: GitHub punya commit yang belum ada di sini. Jalankan 'periksa' dulu."; exit 1
    fi
    # shellcheck disable=SC2086
    rsync -rc --delete $SKIP "$HERE/" "$CLONE/"
    if git -C "$CLONE" ls-files -o -c --exclude-standard | grep -E '\.jks$|\.keystore$|(^|/)keystore\.properties$'; then
        say "kirim: berkas kunci ikut tersalin. Dibatalkan."; exit 1
    fi
    AU=$(git -C "$CLONE" log -1 --format='%an'); AE=$(git -C "$CLONE" log -1 --format='%ae')
    git -C "$CLONE" add -A
    if git -C "$CLONE" diff --cached --quiet; then say "kirim: tidak ada perubahan"; exit 0; fi
    git -C "$CLONE" -c user.name="$AU" -c user.email="$AE" commit -q -m "$MSG"
    git -C "$CLONE" push -q "https://x-access-token:$GH_TOKEN@$REPO" "HEAD:refs/heads/$BRANCH" 2>&1 | hide
    say "terkirim: $(git -C "$CLONE" log -1 --format='%H') ke cabang $BRANCH"
}

case "${1:-}" in
    alat) alat ;;
    periksa) periksa ;;
    pulihkan) pulihkan ;;
    kirim) shift; kirim "$@" ;;
    *) sed -n '2,12p' "$0"; exit 2 ;;
esac
