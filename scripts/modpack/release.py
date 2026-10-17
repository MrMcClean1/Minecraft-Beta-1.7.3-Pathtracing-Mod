#!/usr/bin/env python3
"""Builds the two GitHub releases into C:\\MinecraftBetaRaytracing\\release\\<version>\\ (not in git).

  Beta PT <version> (the mod repo's release)
    betapt-<version>.jar         the mod on its own (Babric, Beta 1.7.3)
    BetaPT.zip                   the vanilla pack: a ready Prism Launcher / MultiMC instance, Babric + the mod
  Beta PT Modpack <version> (the modpack repo's release)
    BetaPT-Modpack.zip           Prism Launcher / MultiMC instance with the openly licensed mods bundled (CREDITS.md,
                                 licences inside each jar). The classic mods (IndustrialCraft 2, RedPower,
                                 Equivalent Exchange, Twilight Forest) have no clear licence to re-share, so the
                                 launcher downloads them from the Internet Archive before the first launch
                                 (get-classic-mods.jar, any OS, checks each file's SHA-1).
    BetaPT-Modpack-Server.tar.gz Babric server with the open mods; Mojang's server jar and RedPower's server files
                                 are downloaded on first start.
The pack files have no version in their names, so .../releases/latest/download/<file> always gets the newest
(Prism Launcher: Add Instance, Import, paste that link). Each instance's name and notes carry the version.
Usage: release.py <betapt jar> <version> <Beta PT Dev instance folder>"""
import io, json, os, re, shutil, sys, tarfile, zipfile

jar, ver, dev = sys.argv[1], sys.argv[2], sys.argv[3]
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
PACK = os.path.join(ROOT, "modpack")
OUT = os.path.join(ROOT, "release", ver)
os.makedirs(OUT, exist_ok=True)
sys.path.insert(0, HERE)
import fetch  # the mod lists and the archive address

ARCH = fetch.ARCH
CLASSIC_CLIENT = [n for n, side in fetch.CLASSIC.items() if side == "client"]
CLASSIC_SERVER = [n for n, side in fetch.CLASSIC.items() if side == "server"]
SOURCES = {}
for line in open(os.path.join(PACK, "SOURCES.txt"), encoding="utf-8").read().splitlines()[1:]:
    side, name, size, src = line.split("\t")
    SOURCES[name] = src
LICENCES = {"StationAPI": "MIT", "apron": "MIT (patched copy, see below)", "aether": "MIT", "accessoryapi": "CC0-1.0",
            "mojangfixstationapi": "LGPL-3.0", "modmenu": "MIT", "InventoryTweaks": "MIT", "BlockHelper": "CC-BY-NC-SA-4.0",
            "betterworldoptions": "MIT", "GlassConfigAPI": "CC0-1.0", "glass-networking": "MIT", "mod-remapping-api": "CC0-1.0",
            "Buildcraft": "MMPL-1.0.1", "AlwaysMoreItems": "MIT", "NyaLib": "MIT", "UniWrench": "MIT", "ee-balance": "MIT (Beta PT Modpack)",
            "iron-chest": "GPL-3.0-or-later", "terminal": "MIT", "food_stacks": "MIT", "tams-backpacks": "CC0-1.0",
            "netherstorage": "CC0-1.0", "appleslices": "MIT", "stapi-mocreatures": "GPL-3.0-only", "betterf3": "MIT",
            "logisticspipes": "MMPL-1.0.1", "ReiMinimap": "MIT", "InvTweaks-1.31": "MIT (patched copy, see below)"}

def licence(name):
    return next((v for k, v in LICENCES.items() if name.startswith(k)), "see the jar")

def mod_info(path):
    try:
        with zipfile.ZipFile(path) as z:
            m = json.loads(z.read("fabric.mod.json"))
        authors = ", ".join(a if isinstance(a, str) else a.get("name", "") for a in m.get("authors", []))
        return m.get("name", os.path.basename(path)), m.get("version", ""), authors
    except Exception:
        if os.path.basename(path).startswith("BlockHelper"): return "Block Helper", "2.0.0-pre12", "ThexXTURBOXx"
        return os.path.basename(path), "", ""

def credits(mod_files, title):
    out = [f"# {title}: credits\n", "Every mod here is the work of its authors and keeps its own licence (the licence file is inside each jar).",
           "Bundled because the licence allows sharing it. Nothing here is endorsed by the authors.\n",
           "| Mod | Version | Authors | Licence | Source |", "|---|---|---|---|---|"]
    for f in sorted(mod_files):
        name, v, authors = mod_info(f)
        base = os.path.basename(f)
        src = SOURCES.get(base, SOURCES.get(base.replace("-betapt", ""), "")).split(" ")[-1]
        out.append(f"| {name} | {v} | {authors} | {licence(base)} | {src} |")
    out += ["", "Apron is a modified copy (apron-3.5.0-betapt.jar): its compatibility fixes for mods that aren't in this pack",
            "are made optional so the game starts (patch-apron.py in the Beta PT source). Apron's MIT licence: licenses/Apron-LICENSE.txt.",
            "", "Not included, downloaded on first launch (no clear licence to re-share): IndustrialCraft 2, RedPower,",
            "Equivalent Exchange and Twilight Forest, from the Internet Archive's Minecraft Beta 1.7.3 Mod Archive."]
    return "\n".join(out) + "\n"

def instance_cfg(name, notes, mem, prelaunch=None):
    lines = ["InstanceType=OneSix", f"name={name}", f"notes={notes}", "OverrideMemory=true", f"MaxMemAlloc={mem}",
             "MinMemAlloc=1024", "OverrideJavaArgs=true", "JvmArgs=-Dsun.java2d.uiScale=1"]
    if prelaunch: lines += ["OverrideCommands=true", f"PreLaunchCommand={prelaunch}"]
    return "\n".join(lines) + "\n"

def add_dir(z, src, arc):
    for d, _, files in os.walk(src):
        for f in files:
            p = os.path.join(d, f)
            z.write(p, os.path.join(arc, os.path.relpath(p, src)))

def patch_for_release(name, text, java):
    """The dev instance's component patches, made fit for anyone: the window size comes from the launcher (the dev
    instance asks for 2560x1440), and the Java versions it may run on are the ones the pack needs, so Prism Launcher
    picks (or downloads, Mojang's java-runtime-delta is Java 21) the right one by itself."""
    if name == "babric.json":
        text = re.sub(r" --width \d+ --height \d+", "", text)
    if name == "net.minecraft.json":
        m = json.loads(text)
        m["compatibleJavaMajors"] = java
        m["compatibleJavaName"] = "java-runtime-delta"
        text = json.dumps(m, indent=4) + "\n"
    return text

def instance_zip(path, folder, cfg, mods, extra, java):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr(f"{folder}/instance.cfg", cfg)
        z.write(os.path.join(dev, "mmc-pack.json"), f"{folder}/mmc-pack.json")
        pdir = os.path.join(dev, "patches")
        for f in sorted(os.listdir(pdir)):
            z.writestr(f"{folder}/patches/{f}", patch_for_release(f, open(os.path.join(pdir, f), encoding="utf-8").read(), java))
        z.writestr(f"{folder}/.minecraft/config/betapt.properties", "# Beta Path Tracer settings\nenabled=true\nborderless=false\nautotest=false\n")
        z.write(jar, f"{folder}/.minecraft/mods/betapt.jar")
        for m in mods: z.write(m, f"{folder}/.minecraft/mods/{os.path.basename(m)}")
        for arc, data in extra.items():
            if isinstance(data, bytes): z.writestr(f"{folder}/{arc}", data)
            else: z.writestr(f"{folder}/{arc}", data)
    print("wrote", path)

# ---- 1. the mod
shutil.copyfile(jar, os.path.join(OUT, f"betapt-{ver}.jar"))
VANILLA_README = f"""Beta PT {ver}: Minecraft Beta 1.7.3 with the path tracer (Babric).
Settings: Options, Video Settings, Path Tracer. F7 turns the path tracer on and off, F4 steps through the presets.
Help, settings and known limits: https://github.com/MrMcClean1/Minecraft-Beta-1.7.3-Pathtracing-Mod
"""
instance_zip(os.path.join(OUT, "BetaPT.zip"), "BetaPT", instance_cfg(f"Beta PT {ver}", f"Beta 1.7.3 with the path tracer ({ver}). Java 17 or newer.", 4096),
             [], {"README.txt": VANILLA_README}, [17, 21])

# ---- 2. the modpack (client)
# the pack as the modpack repo has it (its client instance and server are what the players and the Pi run); the
# classic mods aren't in it (the downloader gets them), the pack's own patched Inventory Tweaks is
REPO_PACK = os.path.join(ROOT, "modpack-repo")
client = os.path.join(REPO_PACK, "client", "instance", ".minecraft", "mods")
open_mods = sorted(os.path.join(client, f) for f in os.listdir(client)
                   if os.path.isfile(os.path.join(client, f)) and f != "betapt.jar"
                   and (f.endswith(".jar") or f == "InvTweaks-1.31-betapt.zip"))
def classic_downloader():
    """get-classic-mods.jar from classic-mods/GetClassicMods.java (Java 8 bytecode, so any Java runs it)."""
    import subprocess, tempfile
    jh = os.environ.get("JAVA_HOME") or os.path.expanduser("~/jdk21")
    javac = os.path.join(jh, "bin", "javac") if os.path.exists(os.path.join(jh, "bin", "javac")) else shutil.which("javac")
    if not javac: sys.exit("release.py needs a JDK (javac) for get-classic-mods.jar: set JAVA_HOME")
    src = os.path.join(HERE, "classic-mods", "GetClassicMods.java")
    names = set(urllib_unquote(n) for n in CLASSIC_CLIENT) - {"InvTweaks-1.31_b173.zip"}  # shipped patched, not downloaded
    # second column: the file in the archive (the first is the name it's saved as, some are renamed or unpacked)
    listed = set(urllib_unquote(n) for n in re.findall(r'\{"[^"]+", "([^"]+)"', open(src, encoding="utf-8").read()))
    if not names <= listed: sys.exit(f"fetch.py's classic mods {sorted(names - listed)} aren't in GetClassicMods.java")
    with tempfile.TemporaryDirectory() as d:
        subprocess.run([javac, "--release", "8", "-nowarn", "-encoding", "UTF-8", "-d", d, src], check=True)
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: GetClassicMods\r\n\r\n")
            z.write(os.path.join(d, "GetClassicMods.class"), "GetClassicMods.class")
            z.write(src, "GetClassicMods.java")
        return buf.getvalue()

def urllib_unquote(s):
    import urllib.parse
    return urllib.parse.unquote(s)
TF_SETTINGS = open(os.path.join(ROOT, "modpack-repo", "client", "instance", ".minecraft", "config", "betapt-settings.properties"),
                   encoding="utf-8").read()  # the modpack's defaults (render scale, the Twilight Forest's own settings)
# run by Prism Launcher and MultiMC before every launch, with the instance's own Java, on any OS
pre = '"$INST_JAVA" -jar "$INST_DIR/get-classic-mods.jar" "$INST_MC_DIR/mods"'
MODPACK_README = f"""Beta PT Modpack {ver}: Minecraft Beta 1.7.3 with the path tracer, StationAPI, The Aether, IndustrialCraft 2,
BuildCraft, RedPower, Equivalent Exchange, Twilight Forest, Always More Items and more. Needs Java 21.

Before the first launch the launcher runs get-classic-mods.jar, which downloads IndustrialCraft 2, RedPower,
Equivalent Exchange and Twilight Forest from the Internet Archive (they can't be re-shared) and checks each file.

Settings: Options, Video Settings, Path Tracer. F6 turns the path tracer on and off, F4 steps through the presets.
Recipes: open your inventory, click an item (R) for how to make it, right-click (U) for what it's used in.
Help, settings and known limits: https://github.com/MrMcClean1/Minecraft-Beta-1.7.3-Pathtraced-Industrial-Exploration-Modpack
"""
extra = {"get-classic-mods.jar": classic_downloader(),
         "README.txt": MODPACK_README,
         "CREDITS.md": credits(open_mods, "Beta PT Modpack"),
         "licenses/Apron-LICENSE.txt": open(os.path.join(HERE, "licenses", "Apron-LICENSE.txt"), encoding="utf-8").read(),
         # Block Helper's "show advanced info" key off Ctrl (IndustrialCraft's suit key) onto left Alt; Beta keeps its
         # own defaults for every setting not in this file
         # Rei's Minimap keeps its keys in its own file (zoom on Y, so Z stays the sort key)
         ".minecraft/mods/rei_minimap/keyconfig.txt": open(os.path.join(client, "rei_minimap", "keyconfig.txt"), encoding="utf-8").read(),
         ".minecraft/options.txt": open(os.path.join(REPO_PACK, "client", "instance", ".minecraft", "options.txt"), encoding="utf-8").read(),
         # path tracer defaults (from the repo's client instance): render scale 75%, 65% in the Twilight Forest, Leaves Fancy
         ".minecraft/config/betapt-settings.properties": TF_SETTINGS,
         # MineFactory's moving faces off (they painted over grass tops; the downloader sets it each launch too)
         ".minecraft/config/mod_MineFactory.cfg": open(os.path.join(REPO_PACK, "client", "instance", ".minecraft", "config", "mod_MineFactory.cfg"), encoding="utf-8").read()}
instance_zip(os.path.join(OUT, "BetaPT-Modpack.zip"), "BetaPTModpack",
             instance_cfg(f"Beta PT Modpack {ver}", f"Path tracer + StationAPI, Aether, IC2, BuildCraft, RedPower and more ({ver}). Needs Java 21.", 6144, pre),
             open_mods, extra, [21])

# ---- 3. the modpack server
srv = os.path.join(REPO_PACK, "server")
smods = [os.path.join(srv, "mods", f) for f in os.listdir(os.path.join(srv, "mods")) if f.endswith(".jar")]
get = ["#!/usr/bin/env bash",
       "# Downloads what can't be re-shared: Mojang's Beta 1.7.3 server jar (from BetaCraft's archive, checked against",
       "# Mojang's original) and RedPower's server files (Internet Archive). start.sh runs this when they're missing.",
       "set -e", 'cd "$(dirname "$0")"',
       "if [ ! -f minecraft_server.jar ]; then",
       "  curl -fL -o minecraft_server.jar https://files.betacraft.uk/server-archive/beta/b1.7.3.jar",
       "  echo '2f90dc1cb5ca7e9d71786801b307390a67fcf954  minecraft_server.jar' | sha1sum -c -",
       "fi", "mkdir -p mods"]
for n in CLASSIC_SERVER:
    get.append(f"[ -f 'mods/{n}' ] || curl -fL -o 'mods/{n}' '{ARCH}{n}'")
start = open(os.path.join(srv, "start.sh"), encoding="utf-8").read()
if "get-server-files.sh" not in start:
    start = start.replace('cd "$(dirname "$0")"\n', 'cd "$(dirname "$0")"\n[ -f minecraft_server.jar ] || ./get-server-files.sh\n')
props = re.sub(r"(?m)^server-port=.*$", "server-port=25565", open(os.path.join(srv, "server.properties"), encoding="utf-8").read())
readme = open(os.path.join(srv, "README.md"), encoding="utf-8").read().split("\n## Updating the server")[0].replace("35002", "25565")  # the update section is about our own Pi
tpath = os.path.join(OUT, "BetaPT-Modpack-Server.tar.gz")
with tarfile.open(tpath, "w:gz") as t:
    def add_bytes(arc, data, mode=0o644):
        info = tarfile.TarInfo(arc); b = data.encode("utf-8"); info.size = len(b); info.mode = mode
        t.addfile(info, io.BytesIO(b))
    t.add(os.path.join(srv, "libraries"), "betapt-server/libraries")
    for m in smods: t.add(m, "betapt-server/mods/" + os.path.basename(m))
    add_bytes("betapt-server/start.sh", start, 0o755)
    add_bytes("betapt-server/get-server-files.sh", "\n".join(get) + "\n", 0o755)
    add_bytes("betapt-server/server.properties", props)
    add_bytes("betapt-server/README.md", readme)
    add_bytes("betapt-server/CREDITS.md", credits(smods, "Beta PT Modpack server") + "\nlibraries/: Fabric Loader (Apache-2.0), "
              "Sponge Mixin (MIT), ASM (BSD-3-Clause), Babric intermediary mappings (CC0), log4j, Gson, Guava, Apache Commons "
              "(Apache-2.0), SLF4J (MIT), TerminalConsoleAppender (MIT). Each jar carries its own licence.\n")
    add_bytes("betapt-server/licenses/Apron-LICENSE.txt", open(os.path.join(HERE, "licenses", "Apron-LICENSE.txt"), encoding="utf-8").read())
print("wrote", tpath)
