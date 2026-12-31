#!/usr/bin/env bash
# Xcode build phase. A static framework from a Swift package is embedded as an empty stand-in built for the app's
# minimum iOS version, while its Info.plist keeps the version its author wrote. App Store Connect rejects the
# difference with ITMS-90208, so this writes the built version into the Info.plist and signs the framework again.
set -euo pipefail

FRAMEWORKS="$TARGET_BUILD_DIR/$FRAMEWORKS_FOLDER_PATH"
for framework in "$FRAMEWORKS"/*.framework; do
  name="$(basename "$framework" .framework)"
  plist="$framework/Info.plist"
  built="$(xcrun vtool -show-build "$framework/$name" | awk '/minos/ { print $2; exit }')"
  [ -n "$built" ] || { echo "error: no minimum iOS version in $name" >&2; exit 1; }
  [ "$(plutil -extract MinimumOSVersion raw "$plist")" != "$built" ] || continue
  plutil -replace MinimumOSVersion -string "$built" "$plist"
  if [ "${CODE_SIGNING_ALLOWED:-NO}" = YES ] && [ -n "${EXPANDED_CODE_SIGN_IDENTITY:-}" ]; then
    codesign --force --sign "$EXPANDED_CODE_SIGN_IDENTITY" --preserve-metadata=identifier,flags --timestamp=none "$framework"
  fi
  echo "set MinimumOSVersion of $name to $built"
done
"$SRCROOT/../scripts/check-framework-min-os.sh" "$TARGET_BUILD_DIR/$WRAPPER_NAME"
