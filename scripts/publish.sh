#!/usr/bin/env bash
# Builds a signed release and publishes it to this repository for the in-app updater.
# Usage: scripts/publish.sh "What changed in this version"
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew -q :app:assembleRelease
VER=$(grep -o 'versionName = "[^"]*"' app/build.gradle.kts | cut -d'"' -f2)
cp app/build/outputs/apk/release/app-release.apk releases/PureTube.apk
SIZE=$(stat -c %s releases/PureTube.apk)
python3 - "$VER" "$SIZE" "${1:-Bug fixes and improvements.}" <<'PY'
import json, sys
json.dump({"version": sys.argv[1], "size": int(sys.argv[2]), "notes": sys.argv[3], "apk": "releases/PureTube.apk"},
          open("releases/latest.json", "w"), indent=2)
PY
git add -A
git commit -qm "Release $VER"
git -c push.negotiate=true push -q origin main
echo "Published PureTube $VER"
