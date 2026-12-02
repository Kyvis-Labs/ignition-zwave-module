#!/usr/bin/env bash
# Read-only smoke test: connect, print every node with status, battery, wake-up interval, last seen
# and the Overdue flag, then exit. Optional second argument: seconds to print live events.
#   tools/zwave-cli.sh ws://192.168.1.10:3000 [watchSeconds]
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"
mvn -B -q -pl zwave-client compile dependency:build-classpath \
  -Dmdep.outputFile="$here/zwave-client/target/classpath.txt" -Dmdep.includeScope=runtime
exec java -cp "zwave-client/target/classes:$(cat zwave-client/target/classpath.txt)" \
  com.kyvislabs.zwave.client.ZWaveCli "$@" 2> >(grep -v SLF4J >&2)
