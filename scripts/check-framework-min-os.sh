#!/usr/bin/env bash
# Fails if a framework inside an iOS app declares a different minimum iOS version than its binary was built for.
# App Store Connect rejects that with ITMS-90208.
# Usage: scripts/check-framework-min-os.sh <path to Offwire.app>
set -euo pipefail

APP="${1:?usage: scripts/check-framework-min-os.sh <path to .app>}"
[ -d "$APP/Frameworks" ] || { echo "no Frameworks folder in $APP" >&2; exit 1; }

failed=0
for framework in "$APP"/Frameworks/*.framework; do
  name="$(basename "$framework" .framework)"
  declared="$(plutil -extract MinimumOSVersion raw "$framework/Info.plist")"
  built="$(xcrun vtool -show-build "$framework/$name" | awk '/minos/ { print $2; exit }')"
  if [ -n "$built" ] && [ "$declared" = "$built" ]; then
    echo "ok: $name $declared"
  else
    echo "mismatch: $name declares iOS $declared, built for ${built:-unknown}" >&2
    failed=1
  fi
done
exit "$failed"
