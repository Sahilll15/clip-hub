#!/bin/bash
# Builds dist/Clip Hub.app (ad-hoc signed). Usage: ./build-app.sh
set -euo pipefail
cd "$(dirname "$0")"
swift build -c release
APP="dist/Clip Hub.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS"
cp .build/release/ClipHubMac "$APP/Contents/MacOS/ClipHubMac"
cp Info.plist "$APP/Contents/Info.plist"
codesign --force --sign - "$APP"
echo "Built $APP"
