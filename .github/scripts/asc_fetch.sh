#!/usr/bin/env bash
# Fetch the pinned `asc` App Store Connect CLI (the metadata tool) and verify its SHA-256 before use.
#
# `asc` is a THIRD-PARTY binary (github.com/rudrankriyam/App-Store-Connect-CLI), so it is pinned by
# tag AND checksum. To bump: change ASC_VERSION
# and ASC_SHA256 together (the checksum is the `asc_<version>_linux_amd64` line from the release's
# asc_<version>_checksums.txt). A mismatch aborts before the caller can run any apply.
#
# Usage: asc_fetch.sh <dest-path>   (e.g. asc_fetch.sh "$RUNNER_TEMP/asc")
set -euo pipefail

ASC_VERSION="7.27.0"
ASC_SHA256="829b0a42fcdfe522a0be3485132ab87e6765f8d221972e4513a6db229302ebaa"  # asc_7.27.0_linux_amd64
ASC_REPO="rudrankriyam/App-Store-Connect-CLI"

dest="${1:?usage: asc_fetch.sh <dest-path>}"
url="https://github.com/${ASC_REPO}/releases/download/${ASC_VERSION}/asc_${ASC_VERSION}_linux_amd64"

# Retried: GitHub's release-asset CDN answers a transient 504 often enough to fail `metadata` (2 of 10 runs,
# 2026-10-01); the checksum below still guards whatever finally arrives.
curl -fsSL --retry 5 --retry-delay 5 --retry-all-errors --connect-timeout 20 --max-time 120 -o "$dest" "$url"
echo "${ASC_SHA256}  ${dest}" | sha256sum -c -
chmod +x "$dest"
"$dest" --version
