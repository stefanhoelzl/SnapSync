#!/usr/bin/env bash
# Upload the composited listing images to App Store Connect — called by promote.yml only (`docs/release.md`,
# "Screenshots"). The committed raws + headline file are the source of truth; `--replace` makes the live set exactly
# what they compose to, so a screenshot added by hand in the console is removed.
#
# `upload`, NOT `apply`: `asc screenshots apply` is [experimental] and is the tail of a human review flow
# (`review-generate` -> `review-open`, which opens a browser -> `review-approve`), which is useless
# headless. `upload` is the stable App Store command.
#
# `--replace` (the tool refuses it together with `--skip-existing`) keeps the remote screenshots whose checksum
# matches a composed file, uploads the missing ones, and only then deletes the rest. The deletions need `--confirm`;
# the dry run does not. It runs once per promote, never on a merge.
#
# The state gate is OURS, not the tool's — exactly as `asc_metadata_apply.sh` argues: `asc` takes an
# explicit --version and its behaviour on an in-review version is undefined (upstream epic #587). That
# matters MORE here than for text: replacing a screenshot set is destructive.
#
# Env: ASC (path to the asc binary), ASC_APP_ID, plus asc's auth vars (ASC_KEY_ID / ASC_ISSUER_ID /
# ASC_PRIVATE_KEY, ASC_BYPASS_KEYCHAIN=1).
#
# EVERY LOCALE the store page speaks (capability `localization`): one set per `metadata/screenshots/<locale>.json`,
# each composed into `$OUT_DIR/<locale>/`, which the one `--path` upload fans out over (its immediate children are
# locale directories). `./gradlew nativeStrings` keeps that file set equal to the app's languages.
set -euo pipefail
# shellcheck source=.github/scripts/asc_lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/asc_lib.sh"

ASC="${ASC:-${RUNNER_TEMP:-/tmp}/asc}"
APP="${ASC_APP_ID:?ASC_APP_ID is required}"
DEVICE_TYPE="APP_IPHONE_69"   # 1320x2868; App Store Connect scales this class down to smaller iPhones

# State gate (`asc_lib.sh`): only PREPARE_FOR_SUBMISSION / DEVELOPER_REJECTED are editable; none is a green no-op.
asc_require_editable_version upload

# The upload refuses a locale the version has no localization for: create each committed one it lacks (`asc_lib.sh`).
asc_require_version_id "$version" "screenshots"
asc_ensure_localizations "$version_id" "$version"

# Compose from the committed raws. Fails loudly on a missing raw or a wrong output size.
OUT_DIR="${RUNNER_TEMP:-/tmp}/shots-out"
for headlines in metadata/screenshots/*.json; do
  RAW_DIR=screenshots/ios OUT_DIR="$OUT_DIR" bash .github/scripts/compose_screenshots.sh "$(basename "$headlines" .json)"
done

# Show the plan before mutating a public listing. --dry-run reports what would be uploaded/deleted.
echo "=== dry run ==="
"$ASC" screenshots upload --app "$APP" --version "$version" --platform IOS \
  --path "$OUT_DIR" --device-type "$DEVICE_TYPE" --replace --dry-run

echo "=== apply ==="
"$ASC" screenshots upload --app "$APP" --version "$version" --platform IOS \
  --path "$OUT_DIR" --device-type "$DEVICE_TYPE" --replace --confirm
