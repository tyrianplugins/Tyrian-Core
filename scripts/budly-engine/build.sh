#!/usr/bin/env bash
# Builds the detection engine of BuDly from the source of GrimAC (GPLv3, https://github.com/GrimAnticheat/Grim).
# Usage: build.sh <output.jar>      Needs Java 25 in JAVA_HOME.
# Everything that differs from GrimAC is in this file.
set -euo pipefail
COMMIT=6fa07ea # 2.3.76
OUT=$(realpath -m "$1")
WORK=$(mktemp -d)
git clone -q https://github.com/GrimAnticheat/Grim "$WORK/grim"
cd "$WORK/grim"
git checkout -q "$COMMIT"

# change <file> <sed expression>: fails when it changes nothing, for example after an update of GrimAC.
change() { cp "$1" "$1.before"; sed -i "$2" "$1"; ! cmp -s "$1" "$1.before" || { echo "No effect: $2 on $1"; exit 1; }; rm "$1.before"; }

change bukkit/build.gradle.kts 's/name = "GrimAC"/name = "BuDly"/'
change bukkit/build.gradle.kts 's/author = "GrimAC"/authors = listOf("GrimAC", "Tyrian Plugins")/'
# Statistics and update messages of the original would be wrong here.
change bukkit/src/main/java/ac/grim/grimac/platform/bukkit/GrimACBukkitLoaderPlugin.java '/BukkitBStats/d'
for file in common/src/main/resources/config/*.yml; do change "$file" 's/^check-for-updates: true/check-for-updates: false/'; done
# Tyrian decides when staff hear of something and what happens then.
for file in common/src/main/resources/punishments/*.yml; do change "$file" '/\[\(alert\|webhook\|proxy\)\]"/d'; done

# The results are in logs/tyrian-budly.log already.
for file in common/src/main/resources/database/*.yml; do change "$file" '0,/^  enabled: true/s//  enabled: false/'; done

bash ./gradlew :bukkit:shadowJar --no-daemon --no-configuration-cache -Prelease=true -q
JAR=$(ls -S bukkit/build/libs/*.jar | grep -v 'sources\|javadoc' | head -n 1)
mkdir -p "$(dirname "$OUT")" && cp "$JAR" "$OUT"
rm -rf "$WORK"
ls -l "$OUT"
