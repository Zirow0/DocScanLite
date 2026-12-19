#!/usr/bin/env bash
set -euo pipefail

# Runs the Linux Desktop E2E GUI journey (Photo -> Process -> Save)
# and verifies the Android Debug APK build from the shared KMP codebase.
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> [1/2] Running Linux Desktop E2E GUI test (:desktopApp:test)..."
bash ./gradlew :desktopApp:test --console=plain --no-daemon

echo "==> [2/2] Building Android Debug APK (:app:assembleDebug)..."
bash ./gradlew :app:assembleDebug --console=plain --no-daemon

echo ""
echo "Done!"
echo "  Linux GUI screenshots: desktopApp/build/outputs/linux-gui-journey/"
echo "  Android Debug APK:     app/build/outputs/apk/debug/app-debug.apk"
