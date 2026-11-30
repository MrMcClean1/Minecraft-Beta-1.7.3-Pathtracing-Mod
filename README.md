# Beta Path Tracer

Real-time path tracing for Minecraft Beta 1.7.3. Sunlight, moonlight, sky light, torches, lava and fire cast real
light and shadows, light bounces off every surface, and water, ice and glass reflect, while the blocks keep their
Beta textures and shapes. It's a Babric (Fabric for Beta) mod. It uses the GPU's ray tracing hardware through
Vulkan when it can, and an OpenGL compute tracer on any other card with OpenGL 4.3.

![A lake at midday, path traced](docs/images/lake.jpg)

Beta's renderer on the left, the path tracer on the right (same spot, same time of day):

![Beta's renderer and the path tracer side by side](docs/images/beta-vs-traced.jpg)

There's also a modpack built around it, with IndustrialCraft 2, BuildCraft, RedPower, Equivalent Exchange, The
Aether and the Twilight Forest: [Beta 1.7.3: Path Traced Industrial Exploration](https://github.com/MrMcClean1/Minecraft-Beta-1.7.3-Pathtraced-Industrial-Exploration-Modpack).

## Install

The quickest way is the ready-made instance for [Prism Launcher](https://prismlauncher.org/) (or MultiMC):

1. Install Prism Launcher and sign in with your Microsoft account.
2. Click **Add Instance**, then **Import**, and paste this link:
   ```
   https://github.com/MrMcClean1/Minecraft-Beta-1.7.3-Pathtracing-Mod/releases/latest/download/BetaPT.zip
   ```
3. Click OK, then **Launch**.

The instance needs Java 17 or newer. Prism Launcher 9 and newer can download a suitable Java by itself; if it asks,
let it, or install [Java 21 from Adoptium](https://adoptium.net/temurin/releases/?version=21) and choose it under
the instance's Settings, Java. MultiMC's Import from zip takes the same link (MultiMC can't download Java for you).

Already have a Babric Beta 1.7.3 instance? Download `betapt-<version>.jar` from the
[latest release](https://github.com/MrMcClean1/Minecraft-Beta-1.7.3-Pathtracing-Mod/releases/latest) and put it in
the instance's `.minecraft/mods` folder.

In game: Options, Video Settings, **Path Tracer...** for the settings. F7 switches between the path tracer and Beta's
own renderer, F4 steps through the presets (Off, Beta, Faithful, Realistic).

### What your PC needs

- A GPU with OpenGL 4.3 for the OpenGL tracer, which most desktop graphics cards of the last ten years have.
- For the faster hardware tracer, a GPU and driver with Vulkan ray queries and OpenGL/Vulkan memory sharing
  (`VK_KHR_ray_query`, `GL_EXT_memory_object`): AMD RX 6000 and newer, NVIDIA RTX, Intel Arc. If Vulkan can't
  start, the OpenGL tracer takes over by itself.
- It has been developed and tested on one PC with an AMD RX 7900 XT. NVIDIA and Intel cards should work but haven't
  been tried yet; reports are welcome in the Issues.
- On that card at 2560x1440, without upscaling, a frame takes about 8 to 12 ms with the hardware tracer and 10 to
  14 ms with the OpenGL one, depending on the scene and the effects. Render scale with FSR brings that down.

## What it does

- Sun, moon and sky light with soft shadows, through leaves too; one or two bounces of light off every surface.
- Torches, glowstone, lava, fire and other light blocks light the world in their own colour, and so does a torch in
  your hand (or in another player's).
- Reflections on water, ice and glass, and optionally on iron, gold and diamond blocks and obsidian.
  [LabPBR](https://shaderlabs.org/wiki/LabPBR_Material_Standard) texture packs add their own smoothness, metal and
  glow.
- Mobs, players and your own hand can be traced too, so they cast shadows and catch the light.
- Optional effects: wet surfaces and puddles in rain, god rays, rain haze, snow sparkle, waving plants, water
  waves, darker nights.
- A denoiser built for one ray per pixel, and AMD FidelityFX Super Resolution 3.1 so you can trace fewer pixels
  and upscale.
- Style presets from "as Beta as possible" to realistic light, Quality levels Very Low to Very High (or Auto, picked by your frame rate), and settings per dimension (the Nether, the Aether or the
  Twilight Forest can each keep their own).
- Works with StationAPI and modded blocks and mobs: their shapes and textures are read from what Beta's own
  renderer draws, so custom-rendered blocks such as RedPower gates and BuildCraft engines look right.
- Client only. It works in single player and on any Beta 1.7.3 server, and nothing needs installing on the server.

| | |
|---|---|
| ![God rays through leaves](docs/images/god-rays.jpg) | ![Light blocks at night](docs/images/lights-night.jpg) |
| ![A forest at midday](docs/images/forest.jpg) | ![Rain with wet surfaces](docs/images/rain.jpg) |

## Settings

Options > Video Settings > Path Tracer... Changes show straight away and are saved when you press Done.

**Per-dimension settings:** the button at the top says whose settings you're changing. "Settings for: every dimension" is the shared set. Click it while you're in a dimension (the Nether, the Twilight Forest, the Aether) to give that dimension its own copy: it starts as the settings you have now, and whatever you change there is saved for that dimension only and comes back every time you go there. Click it again to drop them and use the shared set. Everything on the screen is included, the path tracer on/off and Vulkan/OpenGL choice too. The modpack starts the Twilight Forest with its own Render scale (65%), Leaves: Fancy.

| Setting | What it does |
|---|---|
| Path tracer | RT hardware (Vulkan), OpenGL, or OFF (Beta's own renderer). If Vulkan can't start, OpenGL takes over by itself |
| Denoiser | Advanced (reacts quickly when light changes), Standard, or OFF (the raw grainy image) |
| Look | Beta (flat, bright, faithful) through Realistic (real sun angles, darker shadows) |
| Brightness | On top of the automatic exposure |
| Render scale, Upscaler, Sharpening | Trace fewer pixels and upscale (AMD FSR 3.1, a basic upscaler, or off) |
| Path-traced mobs | Mobs and players cast and receive traced light. Needed for the traced hand |
| Cloud shadows | How dark the moving cloud shadows are, or OFF |
| Trace distance | How far rays look; Auto follows Beta's render distance |
| Leaves | Fancy (see-through, dappled light) or Fast (solid, like Beta's Fast graphics). Fast is much quicker in thick forests such as the Twilight Forest |
| Particles, rain | Drawn in the brightness of the traced light where they are, or as Beta did |
| Torch | Torches (and glowstone, jack o'lanterns, lava buckets) carried by you, by everyone, or dropped, light the world |
| Hand | Drawn by Beta in the traced light's colour, or fully traced (casts shadows). A traced hand shows even where it reaches into a wall you stand against, as Beta draws it; Hand collision on the Effects page lets the wall hide it |
| Reflect | OFF, Water (water, ice, glass), or All (also iron, gold, diamond blocks and obsidian) |
| Style | Off (Beta's own renderer), Beta, Faithful or Realistic sets all of the look-related settings and effects at once; "Custom" once you change one. F4 steps through them in game |
| Quality | Very Low, Low, Medium, High or Very High: the settings that cost frame rate (render scale, trace distance, bounces, denoiser, reflections, traced mobs, leaves), from the fastest to the best looking; "Custom" once you change one. **Auto** tries them from Very High down for a few seconds each and keeps the best one that holds 60 fps (it says which in chat). The style, brightness and effects stay as they are |
| Effects... | The optional effects page, below |

**Effects** (Path Tracer... > Effects..., each its own switch; the presets set them too: Beta none, Faithful wet surfaces and god rays, Realistic all six):

| Effect | Default | What it does |
|---|---|---|
| Wet surfaces | ON | While it rains where you are, anything open to the sky darkens and turns glossy; flat ground gets puddles that reflect like still water. Needs Reflect: Water or All for the reflections. Not in snowy or dry biomes |
| Rain haze | OFF | Rain pulls the fog in, like a storm |
| God rays | ON | Sunlight scattered by the air, in shafts through leaves and gaps. The costliest effect: up to 4 extra rays a pixel looking toward the sun, 1 looking away (about 1 to 3 ms at 1440p) |
| Snow sparkle | OFF | A few texels of snow and ice glint in the sun |
| Waving plants | OFF | Leaves, grass, flowers, saplings, crops and reeds sway, more in rain (the texture moves inside its block) |
| Water waves | OFF | Ripples on water, so its reflections shimmer |
| Nights | Bright | Dark dims the picture as the sun sets (up to 40% at midnight) for Beta's darker nights. Not in the Nether or the Twilight Forest, which have no night |
| Hand collision | Off | With Hand: Traced, On lets blocks hide the part of the hand that reaches into them (standing against a wall). Off shows the whole hand, lit from just in front of the wall |

The same page has the test switch: **Test at title screen: Off / Quick / Full / Multiplayer / Benchmark**. Pick one and go back to the
title screen (or start the game next time): the test runs once, then switches itself off and leaves you in the game.
Quick takes a few minutes (one gallery page, the presets and menus, the effects, the Nether); Full is everything;
Multiplayer joins `test.server` from `config/betapt.properties` (a quick run); Benchmark is the timing run (cost of
each part of a frame, time-of-day shots, then `autotest.server` if set), with effects off so it compares with older
runs and the effects timed on their own lines. It works the same in the vanilla pack and the modpack. Reports go to
`.minecraft/betapt/modtest/` (Benchmark: `.minecraft/betapt/runs/`).

**Running slowly?** The modpack starts at Render scale 75% (65% in the Twilight Forest) with Leaves: Fancy. In order of how much they help: Render scale 67 to 75% with FSR (hard to tell apart at 1440p), Leaves: Fast in forests, a shorter Trace distance (or Beta's render distance on Normal), then Bounces 1. Right after you arrive somewhere new the world is still being generated and read in, so the first seconds are always slower.

Keys (change them in Options, Controls): F4 steps through the presets (Off, Beta, Faithful, Realistic; the name shows in chat), F7 path tracer on/off, Home cycles the view (traced, debug maps; it was F8, which is also Beta's smooth camera and slowed the mouse), F9 denoiser, F10 look, F3 shows timings. If another mod already uses one of these keys, the path tracer's key moves to F6, F12, Home, End, Insert or Page Up (the log says which); in the modpack, Block Helper takes F7 and F9.

**Fancy leaves, cheaper:** the light that bounces around (and the effects' extra rays) sees leaves as solid blocks, the way Leaves: Fast draws them; what you look at directly, the sun's dappled shadow on it and reflections keep Fancy leaves. That was most of what Fancy leaves cost in forests.

**A world that keeps changing** (snow settling while it snows, leaves decaying, crops, water, machines switching on and off) re-reads a whole chunk for each change. Changes within 2 chunks of you show at once; farther ones a few a frame (a far snow layer shows a moment late). The vanilla test had dropped to 7 fps with Vulkan while snow fell.

**Vulkan chunk memory:** chunk buffers come from a few 64 MB blocks of video memory rather than one allocation each (Windows drivers cap a program at about 4,096 allocations, and a Far render distance came close). The buffers and search trees are made on a background thread, and a chunk flagged as changed whose blocks are all the same (a light change, a leaf's decay check) isn't sent again.

**Smoother arriving somewhere new:** Beta works through up to 500 queued lighting updates a frame, each up to 32,768 blocks, however long that takes, so a teleport or new terrain could freeze the game for seconds. The mod caps it at 6 ms a frame (big updates cut into slices); the same blocks get lit over a few more frames.

## Texture packs and LabPBR

Block colours follow whatever texture pack is active. A pack can also include LabPBR maps for terrain.png:
`terrain_s.png` (red = smoothness, green = reflectance or metal, alpha = glow) and `terrain_n.png` (bump
normals, DirectX style). They are used while Reflect isn't OFF. `scripts/make-pbr-test-pack.py` makes a small
test pack.

## Multiplayer

Client side only: it works on any b1.7.3 server and nothing needs installing on the server (the vanilla pack needs no
server mods at all). Other players' held torches light the world too, because the server already tells every client
what players are holding. The effects are drawn on your side too; rain comes from the server's weather.

**Multiplayer test (modpack):** with `modtest=true` and `modtest.server=host:port` in `config/betapt.properties`, the
modpack test joins that server instead (you must be an op there, and the server needs EE Balance for its `/pt`
commands). It times both tracers at spawn, lists the modded blocks and block entities the server sent, checks held
torch light on the server and in the tracer (gives itself a torch in an empty hotbar slot, at midnight, and takes it
back), then visits the Nether and the Aether and times each (`-Dbetapt.mpSkylands=true` adds the Skylands). It puts the time of day back at the end.
If the server drops the connection, the report says so, with the last command sent, and the test stops there.
It also checks server health (`/pt tps`: ticks a second, tick times, memory, lighting queues), places a row of the
pack's modded blocks with `/pt setblock` and checks the client got them (then puts back what was there), puts a torch
on them and checks the light reaches the client, starts and stops rain (`/pt weather`), and travels 300 blocks
(`/pt go`) timing how long new ground takes to arrive. On a plain Beta server (the vanilla pack's) it tests joining,
the time of day and the tracer timings, and says the rest needs EE Balance.

## Other mods

- **Modern inventory controls** are built in (single player, on by default): shift-click a crafting result crafts
  all you can, ctrl-click one stack; shift-click moves a stack to the other side (chest and you, hotbar and the rest,
  armour onto you, ore and fuel into the right furnace slot); left- or right-click + drag spreads a stack; double-click
  gathers; a number key over a slot swaps it with that hotbar slot. Each can be switched off in
  `.minecraft/config/inventorycontrols.properties` (`enabled=false`: all of them). On a server they're off (Beta's own
  clicks then), and with InventoryTweaks StationAPI installed (the modpack) they stand aside for it. Don't add
  InventoryTweaks StationAPI to plain Beta without StationAPI: with GlassConfigAPI and Beta PT it froze on a white
  screen when a world opened. Test: an empty file `.minecraft/inventorycontrols-test/run` arms one launch.
- OptiFine / OptiBabric: don't run it alongside this mod; both replace Beta's world rendering.
- Other mods that change how the world, sky or entities are drawn will likely clash the same way.
- StationAPI (the modpack's loader): supported. Modded blocks (IDs up to 4095) are traced with the shapes and
  textures Beta's own renderer draws, including custom-rendered ones (RedPower gates, BuildCraft pipes and
  engines); modded light blocks glow in their own colour; modded mobs are traced from their model boxes. Blocks
  that keep which way they face outside their metadata (Iron Chests' block states, IndustrialCraft's machines in
  their block entity, with their lit front while running) are traced facing the way they were placed.

## Known limits

- One ray per pixel each frame (one or two bounces of light): the image leans on the denoiser.
- Particles and rain are drawn by Beta and lit by the tracer, not traced themselves.
- Only tested on one PC with one AMD card.

## Building from source

Needs Java 21.

```
./gradlew build                   # Windows: gradlew build. The mod jar lands in build/libs/
```

Copy `build/libs/betapt-<version>.jar` into an instance's `.minecraft/mods/` folder. For development,
`scripts/deploy.sh` builds, checks every shader compiles, and copies the jar into the "Beta PT Dev" instance.
`scripts/modpack/release.py` builds the release files: the mod jar, the vanilla pack (`BetaPT.zip`) and the
modpack's instance and server (`BetaPT-Modpack.zip`, `BetaPT-Modpack-Server.tar.gz`). The pack files have no
version in their names, so `releases/latest/download/<file>` always points at the newest one.

## How it works (short)

Each frame the mod skips Beta's world drawing, traces the loaded chunks on the GPU, denoises the light,
applies exposure and FSR, and lets Beta draw the HUD, hand and particles on top. The OpenGL tracer walks a
voxel copy of the world; the Vulkan tracer builds a ray-tracing tree per chunk. Both share their lighting
code (`pt_base.glsl`, `pt_light.glsl`), so they look the same. `test/AutoTest` runs a full automated check
(screenshots, timings, a multiplayer join) when `autotest=true` is set in `config/betapt.properties`.

## Credits and license

The mod is MIT licensed, a personal project by MrMcClean. Not affiliated with Mojang or Microsoft.

- AMD FidelityFX Super Resolution 3.1 (MIT), ported to OpenGL: `shaders/fsr3/`.
- LWJGL 3 (BSD) for the Vulkan side.
- Babric and the Fabric toolchain.

## Optional Alpha 1.1.2_01 look

`scripts/alpha-pack/build-alpha-pack.bat` (needs Java) builds **Alpha 1.1.2_01.zip**, a texture pack, from Mojang's own Alpha and Beta jars (it downloads them from Mojang's launcher servers and checks their checksums; nothing of Mojang's is stored here). Alpha and Beta 1.7.3 share almost every texture, so the pack carries what differs: grass, leaves and water in Alpha's flat green and blue with no biome colours, Alpha's cobblestone, cobweb, ladder, rails and brick, its block-breaking cracks, rain and particles. Put the zip in the instance's `.minecraft/texturepacks` folder and pick it under Mods and Texture Packs. It works with the path tracer on either backend.
