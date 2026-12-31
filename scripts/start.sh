#!/usr/bin/env bash
# Starts Tyrian with settings that suit a Minecraft server: little memory, a quick start.
# Usage: ./start.sh [memory in GB] [lean]     (default 4; leave at least 1 to 2 GB for the system)
# lean uses even less memory, but every tick takes a little longer.
# The first stop after an update takes some seconds longer, because the start cache is written then.
set -eu
MEMORY=${1:-4}
JAVA=${JAVA:-java}
JAR=$(ls -t tyrian-*.jar 2>/dev/null | head -n 1 || true)
[ -n "$JAR" ] || { echo "Put this script next to the tyrian-*.jar"; exit 1; }

FLAGS=(
  # Takes memory only when it is needed and gives it back later.
  -Xms512M "-Xmx${MEMORY}G" -XX:G1PeriodicGCInterval=60000 -XX:+UnlockExperimentalVMOptions
  -XX:+UseG1GC -XX:+UseStringDeduplication -XX:ReservedCodeCacheSize=160M
)
if [ "${2:-}" = lean ]; then
  FLAGS+=(-XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=25 -XX:G1NewSizePercent=20)
else
  FLAGS+=(-XX:MinHeapFreeRatio=40 -XX:MaxHeapFreeRatio=60 -XX:G1NewSizePercent=15)
fi
export MALLOC_ARENA_MAX=${MALLOC_ARENA_MAX:-2} # less memory outside of Java's own
VERSION=$("$JAVA" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)
if [ "${VERSION:-0}" -ge 25 ]; then
  FLAGS+=(-XX:+UseCompactObjectHeaders) # smaller objects
fi

# The start cache keeps prepared classes. Java only accepts it when the jars are started directly instead of through the big one.
inside() { unzip -p "$JAR" "META-INF/$1" 2>/dev/null; }
MAIN=$(inside main-class || true)
if [ "${TYRIAN_CACHE:-yes}" = yes ] && [ -n "$MAIN" ] && [ "${VERSION:-0}" -ge 21 ]; then
  # Lines of "checksum  path". An updated jar unpacks to the same paths, so only the checksums tell old files from new ones.
  FILES=$( (inside versions.list | sed 's|^\([^\t]*\)\t[^\t]*\t|\1  versions/|'; echo; inside libraries.list | sed 's|^\([^\t]*\)\t[^\t]*\t|\1  libraries/|') | tr -d '\r' | sed '/^$/d')
  complete() { sha256sum --check --status <<< "$FILES" 2>/dev/null; }
  complete || "$JAVA" -Dpaperclip.patchonly=true -jar "$JAR"
  if complete; then
    # Another jar, Java or memory size needs another cache.
    NAME=".tyrian-start-$( (echo "$JAR $MEMORY ${2:-}"; "$JAVA" -version 2>&1; wc -c < "$JAR") | cksum | cut -d ' ' -f 1)"
    find . -maxdepth 1 -name '.tyrian-start-*' ! -name "$NAME*" -delete
    # Java lists every class it cannot prepare. That is normal and only confusing.
    if [ "$VERSION" -ge 25 ]; then
      FLAGS+=("-Xlog:aot*=error" "-Xlog:cds*=error")
      if [ -s "$NAME.aot" ]; then FLAGS+=("-XX:AOTCache=$NAME.aot"); else FLAGS+=("-XX:AOTCacheOutput=$NAME.aot"); fi
    else
      FLAGS+=("-Xlog:cds*=error" -XX:+AutoCreateSharedArchive "-XX:SharedArchiveFile=$NAME.jsa")
    fi
    exec "$JAVA" "${FLAGS[@]}" -cp "$(sed 's/^[^ ]*  //' <<< "$FILES" | paste -sd ':')" "$MAIN" --nogui
  fi
fi
exec "$JAVA" "${FLAGS[@]}" -jar "$JAR" --nogui
