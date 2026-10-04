# Later: optional support for classic Beta 1.7.3 mods

Noted Oct 2026, to pick up after core development (M8/M9).

| Mod | What it adds |
|---|---|
| IndustrialCraft (IC1 / IC2) | Electricity (EU), nuclear reactors, mining drills, macerators, nano armour |
| BuildCraft | Pipes, auto-crafting tables, quarries, engines |
| The Aether | A floating-island sky dimension with its own dungeons, mounts and rules |
| Better Than Wolves (BTW) | Windmills, waterwheels, mechanical power, gritty tech/survival progression |
| RedPower | Red alloy wiring, microblocks (covers, panels), logic gates, frames |

Optional means: the path tracer must keep working with none of them installed, and
detect each one at runtime instead of depending on it.

## What each will likely need (first guesses, to verify)

- **Loader.** These mods were built for ModLoader / Forge of the time, not Fabric/Babric.
  First question: what lets them run alongside this mod (a ModLoader bridge for Babric,
  or a StationAPI port of the mod). That decides everything else.
- **Custom block shapes.** Modded blocks use their own render types. Today the block table
  turns unknown render types into "skip" (invisible to the tracer). Needed: a fallback that
  draws unknown blocks as full cubes, then per-mod shape rules (BuildCraft pipes, RedPower
  covers/panels/wires, BTW gears and axles, IC2 cables).
- **Extra texture sheets.** IC2, BuildCraft and RedPower load their own sprite sheets
  besides terrain.png. The tracer reads only terrain.png, so it needs a multi-atlas lookup.
- **Light-emitting blocks.** Machines, lamps and reactors that glow need entries in the
  emission table, ideally read from each block's light level automatically.
- **The Aether.** A new dimension: its own sky colour, fog, sun behaviour and light rules,
  plus Aether glowstone/ambrosium light sources and aerclouds (translucent).
- **Moving parts.** BTW and BuildCraft animate gears, pistons and engines with tile-entity
  renderers; those draw as entities (ModelPart or custom quads) and may need the M6
  entity-capture path extended.
- **Autotest.** Add a modded gallery (a few blocks from each mod) when a mod is present.
