#!/bin/sh
# Opens the 2FA export the tests wrote (app/build/2fa/contoh.zip) with a real archive program
# and its password, the way a person would with ZArchiver, and compares what comes out.
# Skipped when the tests have not run or no 7-Zip is installed.
set -eu
DIR=$(cd "$(dirname "$0")/.." && pwd)/app/build/2fa
Z=$(command -v 7zz || command -v 7z || command -v 7za || true)
if [ ! -f "$DIR/contoh.zip" ]; then echo "zip 2fa: dilewati, jalankan uji Robolectric dulu"; exit 0; fi
if [ -z "$Z" ]; then echo "zip 2fa: dilewati, 7-Zip tidak terpasang"; exit 0; fi
PW=$(cat "$DIR/sandi.txt")
rm -rf "$DIR/keluar" "$DIR/salah"
if ! "$Z" x -y -p"$PW" -o"$DIR/keluar" "$DIR/contoh.zip" > "$DIR/7z.log" 2>&1; then echo "zip 2fa: GAGAL, 7-Zip tidak bisa membukanya"; tail -5 "$DIR/7z.log"; exit 1; fi
if ! cmp -s "$DIR/contoh.txt" "$DIR/keluar/"*.txt; then echo "zip 2fa: GAGAL, isi berbeda dari yang ditulis"; exit 1; fi
if "$Z" x -y -p"sandi lain 123" -o"$DIR/salah" "$DIR/contoh.zip" > /dev/null 2>&1 && cmp -s "$DIR/contoh.txt" "$DIR/salah/"*.txt; then echo "zip 2fa: GAGAL, terbuka dengan sandi yang salah"; exit 1; fi
METHOD=$("$Z" l -slt -p"$PW" "$DIR/contoh.zip" | grep "^Method" | head -1 | cut -d= -f2)
echo "zip 2fa: ok, dibuka $(basename "$Z") dengan sandinya, isi sama, metode$METHOD"
