#!/usr/bin/env python3
"""Downloads the Beta PT modpack's mods (not kept in git) into ../../../modpack/<side>/ and writes
SOURCES.txt there (file, size, where it came from).
  Modrinth mods: latest b1.7.3 Babric build, plus their required libraries.
  Classic mods (IndustrialCraft 2, RedPower, Equivalent Exchange, Twilight Forest): from the Internet Archive's Beta 1.7.3 mod archive;
  they run on Babric through Apron (a ModLoader/Forge compatibility layer)."""
import json, os, subprocess, sys, urllib.request, urllib.parse

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "..", "modpack"))
MODRINTH = ["stationapi", "apron", "aether-stapi", "accessory-api", "mojangfix-stationapi-edition", "modmenu-beta", "inventorytweaks",
            "block-helper", "better-world-options",
            # BuildCraft: the StationAPI port (DanyGames2014, ralf2oo2; MMPL) runs on the client and the server, unlike
            # the classic 2.1.1, which had no Babric server build. Pulls in NyaLib and UniWrench.
            "buildcraft-stationapi",
            # Always More Items (JEI for Beta, MIT): the recipe viewer, in recipe mode. Needed on the server too: StationAPI
            # checks both sides know the same network packets, so a client with it can't join a server without it.
            "always-more-items"]
# Left out: better-nether-beta 1.0.0-alpha-9 calls StationAPI's old EntityRegister event, which StationAPI 2.0
# alpha.6 removed, so the game crashes at start.
# Apron is saved patched (patch-apron.py): the original crashes at start in this pack, client and server.
SERVER_SKIP = set()
CLIENT_ONLY = {"modmenu-beta", "inventorytweaks", "block-helper", "mojangfix-stationapi-edition"}
ARCH = "https://archive.org/download/minecraftbeta1.7.3modarchive/Minecraft%20Beta%201.7.3%20Mod%20Archive.zip/"
CLASSIC = {  # file in the archive -> sides
    "IndustrialCraft%C2%B2_v1.00_b173.zip": "client",
    "RedPowerCore-1.7.1_b173.zip": "client", "RedPowerLogic-1.7.1_b173.zip": "client", "RedPowerLighting-1.7.1_b173.zip": "client",
    "RedPowerWiring-1.7.1_b173.zip": "client", "RedPowerArray-1.7.1_b173.zip": "client",
    # Equivalent Exchange (Forge 3.55) and Twilight Forest 1.4 (needs ShockAhPI, which Apron provides).
    # No Babric server builds: EE had none for b1.7.3, and Twilight Forest's server version edits the server jar.
    "EquivalentExchange_Forge_3.55_b173.zip": "client", "twilightforest.1p4_b173.zip": "client",
    "RedPowerCore-Server-1.7.1_b173.zip": "server", "RedPowerLogic-Server-1.7.1_b173.zip": "server",
    "RedPowerLighting-Server-1.7.1_b173.zip": "server", "RedPowerWiring-Server-1.7.1_b173.zip": "server",
    "RedPowerArray-Server-1.7.1_b173.zip": "server",
}

def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "betapt-modpack/1.0 (49007405+MrMcClean1@users.noreply.github.com)"})
    return urllib.request.urlopen(req, timeout=120).read()

def modrinth_version(project):
    q = urllib.parse.urlencode({"game_versions": '["b1.7.3"]', "loaders": '["babric"]'})
    vs = json.loads(get(f"https://api.modrinth.com/v2/project/{project}/version?{q}"))
    if not vs: raise RuntimeError("no b1.7.3 Babric build of " + project)
    return vs[0]

def save(side, name, data, source, log):
    for s in (["client", "server"] if side == "both" else [side]):
        d = os.path.join(ROOT, s, "mods"); os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, name), "wb") as f: f.write(data)
        log.append(f"{s}\t{name}\t{len(data)}\t{source}")
    print(f"  {side:6} {name} ({len(data) // 1024} KB)")

def save_apron(name, data, source, log):
    keep = os.path.join(ROOT, "excluded"); os.makedirs(keep, exist_ok=True)
    orig = os.path.join(keep, name.replace(".jar", "-original.jar"))
    with open(orig, "wb") as f: f.write(data)
    patch = os.path.join(os.path.dirname(__file__), "patch-apron.py")
    for side, extra in (("client", []), ("server", ["--server"])):
        out = os.path.join(ROOT, side, "mods", name.replace(".jar", "-betapt.jar")); os.makedirs(os.path.dirname(out), exist_ok=True)
        subprocess.run([sys.executable, patch, orig, out] + extra, check=True)
        log.append(f"{side}\t{os.path.basename(out)}\t{os.path.getsize(out)}\t{source} (patched by patch-apron.py)")

def main():
    log, seen = [], set()
    todo = [(p, "client" if p in CLIENT_ONLY or p in SERVER_SKIP else "both") for p in MODRINTH]
    while todo:
        p, side = todo.pop(0)
        if p in seen: continue
        seen.add(p)
        v = modrinth_version(p)
        f = next(x for x in v["files"] if x.get("primary")) if any(x.get("primary") for x in v["files"]) else v["files"][0]
        src = f"modrinth:{p} {v['version_number']} {f['url']}"
        if p == "apron": save_apron(f["filename"], get(f["url"]), src, log)
        else: save(side, f["filename"], get(f["url"]), src, log)
        for dep in v.get("dependencies", []):
            if dep.get("dependency_type") == "required" and dep.get("project_id"):
                slug = json.loads(get("https://api.modrinth.com/v2/project/" + dep["project_id"]))["slug"]
                todo.append((slug, side))
    for name, side in CLASSIC.items():
        save(side, urllib.parse.unquote(name), get(ARCH + name), "archive.org: " + ARCH + name, log)
    # EE Balance, the pack's own Equivalent Exchange difficulty mod (modpack repo: pack-mod/), built beforehand
    eb = os.path.join(os.path.dirname(__file__), "..", "..", "..", "modpack-repo", "pack-mod", "build", "libs", "ee-balance-1.0.0.jar")
    if os.path.exists(eb): save("both", "ee-balance-1.0.0.jar", open(eb, "rb").read(), "Beta PT Modpack repo pack-mod/ (MIT)", log)
    with open(os.path.join(ROOT, "SOURCES.txt"), "w", encoding="utf-8") as f:
        f.write("side\tfile\tbytes\tsource\n" + "\n".join(log) + "\n")
    print("done:", ROOT)

if __name__ == "__main__":
    main()
