#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
tools="$ANDROID_HOME/build-tools/37.0.0"
if [ ! -d "$tools" ]; then
    tools="$ANDROID_HOME/build-tools/36.0.0"
fi
if [ ! -x "$tools/zipalign" ] || [ ! -x "$tools/apksigner" ]; then
    echo "Install Android Build Tools 37.0.0 or 36.0.0" >&2
    exit 1
fi
keydir=${AUVLO_KEY_DIR:-"$HOME/.local/share/auvlo/signing"}
test -r "$keydir/password" && test -r "$keydir/release.p12" || {
    echo "Missing Auvlo signing files in $keydir" >&2
    exit 1
}
node --test tests/*.test.mjs
./gradlew --max-workers=2 testDebugUnitTest lintRelease assembleRelease
out=app/build/outputs/apk/release
stage=$(mktemp -d "$out/.sign-XXXXXXXX")
trap 'rm -f "$stage/auvlo.apk" "$stage/auvlo.apk.sha256" && rmdir "$stage"' EXIT
apk="$stage/auvlo.apk"
"$tools/apksigner" sign --ks "$keydir/release.p12" --ks-key-alias auvlo \
    --ks-pass "file:$keydir/password" --v4-signing-enabled false \
    --out "$apk" "$out/app-release-unsigned.apk"
"$tools/zipalign" -c -P 16 4 "$apk"
"$tools/apksigner" verify --verbose --print-certs "$apk"
badging=$("$tools/aapt" dump badging "$apk")
printf '%s\n' "$badging" | grep -F "package: name='io.github.mariepop13.auvlo' "
if printf '%s\n' "$badging" | grep -q '^application-debuggable'; then
    echo "Refusing a debuggable release" >&2
    exit 1
fi
for abi in arm64-v8a armeabi-v7a; do
    printf '%s\n' "$badging" | grep '^native-code:' | grep -F "'$abi'" >/dev/null
done
(cd "$stage" && shasum -a 256 auvlo.apk > auvlo.apk.sha256 && shasum -a 256 -c auvlo.apk.sha256)
mv "$apk" "$apk.sha256" "$out/"
