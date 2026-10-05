#!/usr/bin/env bash
# Build the mod and copy it into the "Beta PT Dev" MultiMC instance.
# Runs in the Linux VM that mounts C:\MinecraftBetaRaytracing and the MultiMC folder.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME=$HOME/jdk21 PATH=$HOME/jdk21/bin:$HOME/gradle-9.7.1/bin:$PATH
# Vulkan shaders: rebuilt from source when the compiler is available (scripts/compile-vk-shaders.sh)
if command -v glslangValidator >/dev/null || [ -x "$HOME/glslang/bin/glslangValidator" ]; then
  bash scripts/compile-vk-shaders.sh || { echo "VULKAN SHADER COMPILE FAILED, nothing deployed"; exit 1; }
  python3 scripts/check-gl-shaders.py || { echo "OPENGL SHADER CHECK FAILED, nothing deployed"; exit 1; }
fi
# Stop here if the build fails, so a stale jar never gets deployed.
if ! gradle build --console=plain -q > "$HOME/build.log" 2>&1; then
  grep -v '^w: \|deprecat\|Fixing missing' "$HOME/build.log" | tail -40
  echo "BUILD FAILED, nothing deployed"
  exit 1
fi
MODS=$HOME/mnt/MultiMC/instances/BetaPTDev/.minecraft/mods
mkdir -p "$MODS"
JAR=$(ls build/libs/betapt-*.jar | grep -v sources | tail -1)
# Always the same file name, overwritten in place: deleting files in the MultiMC folder isn't allowed.
cp "$JAR" "$MODS/betapt-dev.jar"
echo "Deployed $(basename "$JAR") to Beta PT Dev"
# the two play instances (scripts/modpack/make-instances.py), if they exist
for I in BetaPT BetaPTModpack; do
  if [ -d "$HOME/mnt/MultiMC/instances/$I/.minecraft/mods" ]; then cp "$JAR" "$HOME/mnt/MultiMC/instances/$I/.minecraft/mods/betapt.jar"; echo "  and to $I"; fi
done
