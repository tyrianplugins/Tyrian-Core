#!/usr/bin/env bash
# Usage: release-notes.sh <CHANGELOG.md> <jar> <previous tag> [version]
# Prints the text of a GitHub release: the changelog section, then download details.
set -euo pipefail
changelog=$1 jar=$2 previous=$3 version=${4:-}
repo="https://github.com/${GH_REPO:-tyrianplugins/Tyrian-Core}"
name=$(basename "$jar")

awk -v version="$version" '
  /^## / { if (printing) exit; if (version == "" || $2 == version) { printing = 1; next } }
  printing { print }
' "$changelog"

cat <<EOF
---

### Download

| | |
|---|---|
| **Server jar** | \`$name\` ($(( $(stat -c %s "$jar") / 1000000 )) MB) |
| **Minecraft** | 1.21.11 |
| **Java** | 21 |
| **SHA-256** | \`$(sha256sum "$jar" | cut -d ' ' -f 1)\` |

**Update:** stop the server, make a backup, replace the jar, start again. New options are added to \`tyrian.yml\` and your own values stay.

This build was started and tested automatically before it was published.
EOF
if [ -n "$previous" ]; then
  echo
  echo "[All code changes]($repo/compare/$previous...${GITHUB_SHA:-main}) · [Full changelog]($repo/blob/main/CHANGELOG.md)"
fi
