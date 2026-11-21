#!/bin/sh
# Builds the Java runtime the packaged app ships, from the JDK that built the core.
#
#   scripts/buildJre.sh                      runtime for this machine, into runtime/jre
#   TINTED_JMODS=/path/to/arm64-jdk/jmods scripts/buildJre.sh runtime/jre-arm64
#
# The second form links a runtime for another architecture from that JDK's jmods. jlink from any
# JDK 21 can do that, as long as the jmods are the same JDK version.
#
# The module list is what the daemon needs and nothing more. jdeps also names java.desktop and
# java.sql, which Jackson refers to for optional support it loads inside a try, so they are not
# shipped. scripts/checkJre.sh proves the daemon runs on the result.
set -eu

MODULES="java.base,jdk.httpserver,java.logging"
OUT="${1:-runtime/jre}"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null || true)}"
if [ -z "$JAVA_HOME" ] || [ ! -x "$JAVA_HOME/bin/jlink" ]; then
  echo "JAVA_HOME must point at a JDK 21 with jlink" >&2
  exit 2
fi
JMODS="${TINTED_JMODS:-$JAVA_HOME/jmods}"
"$JAVA_HOME/bin/java" -version 2>&1 | head -1 | grep -q '"21' || {
  echo "the JDK at $JAVA_HOME is not Java 21" >&2
  exit 2
}

rm -rf "$OUT"
"$JAVA_HOME/bin/jlink" \
  --module-path "$JMODS" \
  --add-modules "$MODULES" \
  --strip-debug --no-header-files --no-man-pages --compress zip-6 \
  --output "$OUT"
echo "runtime at $OUT: $(du -sh "$OUT" | cut -f1), modules $MODULES"
