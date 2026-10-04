#!/usr/bin/env bash
# Build the mod and copy it into the "Beta PT Dev" MultiMC instance.
# Runs in the Linux VM that mounts C:\MinecraftBetaRaytracing and the MultiMC folder.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME=$HOME/jdk21 PATH=$HOME/jdk21/bin:$HOME/gradle-9.7.1/bin:$PATH
gradle build --console=plain -q 2>&1 | grep -v '^w: \|deprecat\|Fixing missing' || true
MODS=$HOME/mnt/MultiMC/instances/BetaPTDev/.minecraft/mods
mkdir -p "$MODS"
JAR=$(ls build/libs/betapt-*.jar | grep -v sources | tail -1)
find "$MODS" -name 'betapt-*.jar' -delete
cp "$JAR" "$MODS/"
echo "Deployed $(basename "$JAR") to Beta PT Dev"
