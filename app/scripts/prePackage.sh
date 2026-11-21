#!/bin/sh
# Refuses to package without the two things the dmg must carry. electron-builder only warns when an
# extraResources source is missing, and the result is a complete-looking dmg whose pill stays red.
set -eu

JAVA=runtime/jre/bin/java
JAR=../core/core-daemon/target/core-daemon.jar
[ -x "$JAVA" ] || { echo "no runtime at $JAVA: run npm run jre first" >&2; exit 1; }
[ -f "$JAR" ] || { echo "no daemon jar at $JAR: build the core first" >&2; exit 1; }
# The runtime must be for this machine, or the packaged app spawns a binary macOS cannot run.
case "$(uname -m):$(file -b "$JAVA")" in
  arm64:*arm64*) ;;
  x86_64:*x86_64*) ;;
  *) echo "the runtime at $JAVA is not for this machine ($(uname -m))" >&2; exit 1 ;;
esac
echo "packaging with $JAVA and $JAR"
