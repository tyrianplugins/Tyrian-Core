#!/usr/bin/env bash
# Usage: check.sh <server jar>
# Starts the server with popular plugins from Modrinth. None of them may be reported, contained or broken.
set -euo pipefail
jar=$(realpath "$1")
cd "$(dirname "$0")/../.." && set -- "$jar"
rm -rf real && mkdir -p real/plugins && cd real
for slug in luckperms viaversion viabackwards worldedit worldguard coreprotect simple-voice-chat spark chunky decentholograms tab-was-taken essentialsx grimac packetevents skinsrestorer bluemap squaremap plan discordsrv geyser multiverse-core fancyholograms axgraves; do
  url=$(curl -fsSG "https://api.modrinth.com/v2/project/$slug/version" --data-urlencode 'loaders=["paper","spigot","bukkit"]' --data-urlencode 'game_versions=["1.21.11"]' 2>/dev/null \
    | jq -r '.[0].files | (map(select(.primary)) + .)[0].url // empty' 2>/dev/null || true)
  if [ -n "$url" ]; then curl -fsSL -o "plugins/$slug.jar" "$url" && echo "got $slug"; else echo "no build for $slug"; fi
done
printf 'online-mode=false\nserver-ip=127.0.0.1\nview-distance=3\nsimulation-distance=3\nlevel-type=minecraft\\:flat\n' > server.properties
mkfifo console
# First without plugins, which also writes the start cache.
cp "$jar" tyrian-check.jar && cp ../scripts/start.sh . && echo eula=true > eula.txt
mv plugins later
(sleep 60; echo stop; sleep 5) | timeout 300 ./start.sh 4 > first.log 2>&1 || true
rm -rf plugins && mv later plugins
ls -l .tyrian-start-* || { cat first.log; exit 1; }
timeout 600 ./start.sh 4 < console > server.log 2>&1 &
server=$!
exec 3> console
for _ in $(seq 1 240); do grep -q 'Done (' server.log && break; kill -0 $server 2>/dev/null || break; sleep 2; done
sleep 30
echo 'tyrian plugin list' >&3; sleep 3
for name in $(grep -oE 'Loading server plugin [A-Za-z0-9_-]+' server.log | awk '{print $4}' | sort -u); do echo "tyrian plugin info $name" >&3; sleep 1; done
sleep 3
echo stop >&3; exec 3>&-
wait $server || true
grep -E 'got |Security\]|Firewall\]|Tyrian|contained|plugin list' server.log || true
sed -n '/tyrian plugin list\|^\[.*\]: [0-9]\+  /p' server.log
grep -iE '\[(cds|aot)|AOTCache' server.log || true
grep 'Done (' first.log server.log
echo '--- full log ---'; cat server.log
echo '--- could not load ---'; grep -E "Could not load|Error occurred while enabling" server.log | cut -c1-250 || true
grep -q 'Done (' server.log
! grep -E 'Suspicious plugin jar|Backdoor contained|Blocked plugin|Unusual connection|quarantine|Could not load' server.log
