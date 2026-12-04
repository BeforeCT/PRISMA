#!/bin/sh
# Builds the Rust core for every Android ABI, then the release APKs.
# Needs: JDK 17, Android SDK + NDK (ANDROID_HOME, ANDROID_NDK_HOME), Rust with the
# Android targets, cargo-ndk, and Gradle 8.9+ on PATH (or GRADLE=/path/to/gradle).
set -e
cd "$(dirname "$0")"

# The signing key decides whether a build can update an existing install. Building
# with a different key gives an APK that phones refuse to install over the old one,
# so a missing key stops the build unless NEW_KEY=1 asks for a fresh one.
# keystore.properties names the key file and holds its passwords; neither is in the repository.
if [ ! -f keystore.properties ]; then
    if [ "$NEW_KEY" != 1 ]; then
        echo "keystore.properties is missing. Put the release key and its keystore.properties here," >&2
        echo "or run NEW_KEY=1 sh build.sh to make a key of your own (see README.md)." >&2
        exit 1
    fi
    keytool -genkeypair -keystore prisma.jks -storepass prisma-dev-key \
        -keypass prisma-dev-key -alias prisma -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Prisma" >/dev/null 2>&1
    printf 'storeFile=prisma.jks\nstorePassword=prisma-dev-key\nkeyAlias=prisma\nkeyPassword=prisma-dev-key\n' > keystore.properties
fi
(cd core && cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../app/src/main/jniLibs build --release)

echo "sdk.dir=$ANDROID_HOME" > local.properties
"${GRADLE:-gradle}" --no-daemon -q :app:assembleRelease

mkdir -p dist
cp app/build/outputs/apk/release/*.apk dist/
ls -la dist
