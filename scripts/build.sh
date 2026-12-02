#!/usr/bin/env bash
# Builds the module into zwave-tag-provider-build/target/: Z-Wave-JS-Tag-Provider-unsigned.modl,
# plus Z-Wave-JS-Tag-Provider.modl signed with the Kyvis Labs key when it is available.
# SIGNING_DIR moves the key (module-signing.pfx, .crt, .password); without it, unsigned only.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"

keys="${SIGNING_DIR:-$HOME/data/kyvis}"
args=(package -B -q "$@")
if [ -f "$keys/module-signing.pfx" ]; then
  SIGNING_PASSWORD="$(cat "$keys/module-signing.password")"
  export SIGNING_PASSWORD
  args+=("-Dsigning.dir=$keys")
else
  echo "no signing key in $keys: building unsigned only" >&2
fi

mvn "${args[@]}"

target="$here/zwave-tag-provider-build/target"
# The gateway provides gson (2.8.9) and must not get ours; Java-WebSocket must be bundled. A
# test-scoped dependency once silently dropped Java-WebSocket from the module.
jars=$(unzip -Z1 "$target/Z-Wave-JS-Tag-Provider-unsigned.modl" | grep '\.jar$')
echo "$jars" | grep -q '^Java-WebSocket-' || { echo "ERROR: Java-WebSocket missing from the module" >&2; exit 1; }
if echo "$jars" | grep -q '^gson-'; then echo "ERROR: gson bundled; Ignition provides it" >&2; exit 1; fi
ls -1 "$target"/*.modl
