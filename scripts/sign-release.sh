#!/usr/bin/env bash
set -euo pipefail

tag="$1"
input="$2"
output="$3"
if [[ ! "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "Expected a release tag in the form v1.2.3." >&2
    exit 1
fi

: "${ANDROID_HOME:?Android SDK path is required}"
: "${ANDROID_KEYSTORE_BASE64:?Configure ANDROID_KEYSTORE_BASE64}"
: "${ANDROID_KEYSTORE_PASSWORD:?Configure ANDROID_KEYSTORE_PASSWORD}"
: "${ANDROID_KEY_ALIAS:?Configure ANDROID_KEY_ALIAS}"
: "${ANDROID_KEY_PASSWORD:?Configure ANDROID_KEY_PASSWORD}"

tools="$ANDROID_HOME/build-tools/35.0.0"
zipalign="$tools/zipalign"
keystore="$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/subflow-signing.XXXXXXXX")"
trap 'rm -f -- "$keystore"' EXIT
printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 --decode > "$keystore"
mkdir -p -- "$output"

for abi in arm64-v8a armeabi-v7a x86_64; do
    unsigned="$input/app-$abi-release-unsigned.apk"
    signed="$output/SubFlow-$tag-$abi.apk"
    "$zipalign" -c -P 16 4 "$unsigned"
    java -jar "$tools/lib/apksigner.jar" sign \
        --ks "$keystore" --ks-key-alias "$ANDROID_KEY_ALIAS" \
        --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
        --v4-signing-enabled false --out "$signed" "$unsigned"
    java -jar "$tools/lib/apksigner.jar" verify --min-sdk-version 26 "$signed"
done

(
    cd "$output"
    sha256sum "SubFlow-$tag-arm64-v8a.apk" "SubFlow-$tag-armeabi-v7a.apk" "SubFlow-$tag-x86_64.apk" > SHA256SUMS.txt
    sha256sum --check SHA256SUMS.txt
)
