#!/usr/bin/env bash
# Run from android-share. Inputs are supplied by the protected signing job.
set -euo pipefail
umask 077
: "${ANDROID_KEYSTORE_BASE64:?Set the release signing keystore}"
: "${ANDROID_KEYSTORE_PASSWORD:?Set the release signing store password}"
: "${ANDROID_KEY_ALIAS:?Set the release signing alias}"
: "${ANDROID_KEY_PASSWORD:?Set the release signing key password}"
: "${ANDROID_SIGNER_SHA256:?Set the pinned Android release certificate fingerprint}"
scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT
printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 -d > "$scratch/release.jks"
unset ANDROID_KEYSTORE_BASE64
tools="$ANDROID_HOME/build-tools/35.0.0"
"$tools/zipalign" -f 4 app/build/outputs/apk/release/app-release-unsigned.apk "$scratch/aligned.apk"
mkdir -p dist
"$tools/apksigner" sign --ks "$scratch/release.jks" --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
  --out "$scratch/signed.apk" "$scratch/aligned.apk"
"$tools/apksigner" verify --print-certs "$scratch/signed.apk" > "$scratch/certs.txt"
actual="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$scratch/certs.txt")"
expected="$(printf '%s' "$ANDROID_SIGNER_SHA256" | tr -d ':' | tr '[:upper:]' '[:lower:]')"
[[ "$expected" =~ ^[a-f0-9]{64}$ && "$actual" == "$expected" ]]
test "$(grep -Ec '^Signer #[0-9]+ certificate SHA-256 digest:' "$scratch/certs.txt")" -eq 1
"$tools/zipalign" -c 4 "$scratch/signed.apk"
mv -- "$scratch/signed.apk" dist/ReelSharing-android.apk
