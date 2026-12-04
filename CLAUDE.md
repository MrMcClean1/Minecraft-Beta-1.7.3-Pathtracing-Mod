# CLAUDE.md (Beta 1.7.3 Path Tracer + Classic Bots)

## Irreducible Rules
- Never `git push` without explicit owner approval; give push commands instead.
- Ask before downloading external files (name, source, size).
- Game tests run muted in background; kill only own test PIDs, never all `javaw`.
- Keep NVIDIA OpenGL ray calls in `pt_light.glsl` inside existing loops (instruction-count inlining limit) and stay within 8 image units (`Fsr3Bindings`). Recompile Vulkan SPIR-V after editing `pt_light.glsl` or `src/vk/glsl`.
- Shared shaders (`fsr3/*.glsl`, `pt_light.glsl`) and `bots/` fixes stay synced across sibling tracers (`alphapt`, `classicpt`, `modpack-repo`, `tekkitsmp-pt`).

## Build & Checks
- Build: `JAVA_HOME` = JDK 21 (`C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot`), `.\gradlew.bat build --no-daemon`.
- Deploy `build/libs/betapt-1.3.8.jar` to `BetaPT`, `BetaPT-Modpack`, `BetaPT-Pack1Test`, and `modpack-repo/client/instance/.minecraft/mods/betapt.jar`.
- Lint & shader parity: `python ..\modpack-repo\tools\repo_lint.py`
