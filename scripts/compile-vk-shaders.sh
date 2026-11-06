#!/usr/bin/env bash
# Recompile the Vulkan shaders to SPIR-V (needs glslangValidator from the Vulkan SDK).
# vkpath.comp includes the lighting shared with the OpenGL tracer from the main shaders folder.
set -euo pipefail
cd "$(dirname "$0")/.."
# glslangValidator: from PATH, or the Khronos release unpacked in ~/glslang (how the build VM has it)
GLSLANG=$(command -v glslangValidator || echo "$HOME/glslang/bin/glslangValidator")
SH=src/main/resources/assets/betapt/shaders
"$GLSLANG" -V --target-env vulkan1.2 -I"$SH" src/vk/glsl/vkpath.comp -o src/vk/resources/vkpath.spv
"$GLSLANG" -V --target-env vulkan1.2 -I"$SH" src/vk/glsl/vkpath_ser.rgen -o src/vk/resources/vkpath_ser.spv
"$GLSLANG" -V --target-env vulkan1.2 src/vk/glsl/vkprobe.comp -o src/vk/resources/vkprobe.spv
