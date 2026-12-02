#!/usr/bin/env bash
# Sets the module-signing secrets in the repo's "release" environment, from the Kyvis key files.
# Run it yourself; it reads the key and password from $SIGNING_DIR (default ~/data/kyvis).
set -euo pipefail
keys="${SIGNING_DIR:-$HOME/data/kyvis}"
repo=Kyvis-Labs/ignition-zwave-module
base64 -w0 "$keys/module-signing.pfx" | gh secret set ZWAVE_SIGNING_PFX_BASE64 -R "$repo" -e release
gh secret set ZWAVE_SIGNING_PASSWORD -R "$repo" -e release < "$keys/module-signing.password"
gh secret list -R "$repo" -e release
