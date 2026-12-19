#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
sdk_dir="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
export ANDROID_HOME="$sdk_dir"
signing_dir="${XDG_DATA_HOME:-$HOME/.local/share}/life-timeline/android-signing"
keystore="$signing_dir/life-timeline.p12"
password="$signing_dir/password"
unsigned="app/build/outputs/apk/release/app-release-unsigned.apk"
signed="app/build/outputs/apk/release/LifeTimeline.apk"
signer=${APKSIGNER:-"$sdk_dir/build-tools/36.0.0/apksigner"}
umask 077

./gradlew "$@" :app:assembleRelease
mkdir -p "$signing_dir"
if [[ ! -e "$keystore" && ! -e "$password" ]]; then
    staging=$(mktemp -d "$signing_dir/.new.XXXXXXXX")
    trap 'rm -rf -- "$staging"' EXIT
    openssl rand -base64 32 > "$staging/password"
    keytool -genkeypair -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 36500 \
        -alias lifetimeline -dname 'CN=Life Timeline' -keystore "$staging/life-timeline.p12" \
        -storepass:file "$staging/password"
    mv -- "$staging/life-timeline.p12" "$keystore"
    mv -- "$staging/password" "$password"
fi
test -r "$keystore" && test -r "$password"
"$signer" sign --ks "$keystore" --ks-key-alias lifetimeline --ks-pass "file:$password" \
    --out "$signed" "$unsigned"
"$signer" verify "$signed"
printf 'Signed APK: %s/%s\n' "$PWD" "$signed"
