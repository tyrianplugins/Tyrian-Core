#!/usr/bin/env bash
# Starts Tyrian with settings that suit a Minecraft server.
# Usage: ./start.sh [memory in GB]     (default 4; leave at least 1 to 2 GB for the system)
set -eu
MEMORY=${1:-4}
JAVA=${JAVA:-java}
JAR=$(ls -t tyrian-*.jar 2>/dev/null | head -n 1 || true)
[ -n "$JAR" ] || { echo "Put this script next to the tyrian-*.jar"; exit 1; }

FLAGS=(
  "-Xms${MEMORY}G" "-Xmx${MEMORY}G"
  -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200
  -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC
  -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M
  -XX:G1ReservePercent=20 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=15
  -XX:G1MixedGCLiveThresholdPercent=90 -XX:SurvivorRatio=32 -XX:MaxTenuringThreshold=1
  -XX:+PerfDisableSharedMem -XX:+UseStringDeduplication
)
VERSION=$("$JAVA" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)
if [ "${VERSION:-0}" -ge 25 ]; then
  FLAGS+=(-XX:+UseCompactObjectHeaders) # smaller objects, less memory
fi
exec "$JAVA" "${FLAGS[@]}" -jar "$JAR" --nogui
