#!/usr/bin/env bash
# Recompile the Vulkan shaders to SPIR-V (needs glslangValidator from the Vulkan SDK).
# vkpath.comp includes the lighting shared with the OpenGL tracer from the main shaders folder.
set -euo pipefail
cd "$(dirname "$0")/.."
SH=src/main/resources/assets/betapt/shaders
glslangValidator -V --target-env vulkan1.2 -I"$SH" src/vk/glsl/vkpath.comp -o src/vk/resources/vkpath.spv
glslangValidator -V --target-env vulkan1.2 src/vk/glsl/vkprobe.comp -o src/vk/resources/vkprobe.spv
