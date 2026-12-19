#!/bin/bash -ex
#
# Copyright 2023 Miklos Vajna
# Copyright 2026 L'enfant do Contributors
#
# SPDX-License-Identifier: MIT
#

#
# This script runs checks, tests, and release packaging for CI/CD.
#

KEYSTORE_CONTENT="${KEYSTORE_BASE64:-${KEYSTORE:-}}"
KEYSTORE_PATH="${SIGNING_STORE_FILE:-app/keystore/plees_keystore.jks}"
CREATED_KEYSTORE=0

cleanup() {
    if [ "$CREATED_KEYSTORE" -eq 1 ] && [ -f "$KEYSTORE_PATH" ]; then
        rm -f "$KEYSTORE_PATH"
    fi
}
trap cleanup EXIT

mkdir -p "$(dirname "$KEYSTORE_PATH")"
if [ -n "$KEYSTORE_CONTENT" ]; then
    echo "$KEYSTORE_CONTENT" | tr -d '\n\r ' | base64 -d > "$KEYSTORE_PATH"
    chmod 600 "$KEYSTORE_PATH"
    CREATED_KEYSTORE=1
fi

./gradlew lintDebug test assembleRelease bundleRelease

# Run connectedAndroidTest only if a device or emulator is connected
if [ -n "${ANDROID_SERIAL:-}" ] || adb get-state 2>/dev/null | grep -q "device"; then
    ./gradlew connectedAndroidTest
fi

tools/license-check.sh

mkdir -p dist

# Collect the release APK and audit offline permissions
if [ -f app/build/outputs/apk/release/app-release.apk ]; then
    ./tools/audit-release-apk.sh app/build/outputs/apk/release/app-release.apk
    cp app/build/outputs/apk/release/app-release.apk dist/
fi

if [ -f app/build/outputs/bundle/release/app-release.aab ]; then
    cp app/build/outputs/bundle/release/app-release.aab dist/
fi

if [ -f app/build/outputs/mapping/release/mapping.txt ]; then
    cp app/build/outputs/mapping/release/mapping.txt dist/
fi

for apk in app/build/outputs/apk/*/release/app-*-release.apk; do
    if [ -e "$apk" ]; then
        cp "$apk" dist/
    fi
done

# vim:set shiftwidth=4 softtabstop=4 expandtab:
