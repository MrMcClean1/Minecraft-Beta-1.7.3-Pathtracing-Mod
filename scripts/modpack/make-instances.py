#!/usr/bin/env python3
"""Creates (or refreshes) two MultiMC instances next to "Beta PT Dev", sharing its Babric setup:
  "Beta PT"          Beta 1.7.3 + Babric + the path tracer only
  "Beta PT Modpack"  the same + the modpack (../../../modpack/client/mods, fetched by fetch.py)
Worlds, options and settings you change in them are kept on refresh; only mods/ is replaced.
Usage: make-instances.py <MultiMC instances folder> <betapt jar>"""
import os, re, shutil, sys

inst_root, jar = sys.argv[1], sys.argv[2]
dev = os.path.join(inst_root, "BetaPTDev")
pack_mods = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "..", "modpack", "client", "mods"))
SETTINGS = "# Beta Path Tracer settings\nenabled=true\nborderless=false\nautotest=false\n"

def make(folder, name, notes, modpack):
    d = os.path.join(inst_root, folder)
    os.makedirs(os.path.join(d, ".minecraft", "mods"), exist_ok=True)
    os.makedirs(os.path.join(d, ".minecraft", "config"), exist_ok=True)
    for f in ("mmc-pack.json", "fabric.png"):
        shutil.copyfile(os.path.join(dev, f), os.path.join(d, f))
    if os.path.isdir(os.path.join(d, "patches")): pass
    else: shutil.copytree(os.path.join(dev, "patches"), os.path.join(d, "patches"))
    cfg = open(os.path.join(dev, "instance.cfg"), encoding="utf-8").read()
    cfg = re.sub(r"(?m)^name=.*$", "name=" + name, cfg)
    cfg = re.sub(r"(?m)^notes=.*$", "notes=" + notes, cfg)
    if modpack: cfg = re.sub(r"(?m)^MaxMemAlloc=.*$", "MaxMemAlloc=6144", cfg)
    open(os.path.join(d, "instance.cfg"), "w", encoding="utf-8").write(cfg)
    props = os.path.join(d, ".minecraft", "config", "betapt.properties")
    if not os.path.exists(props): open(props, "w").write(SETTINGS)
    mods = os.path.join(d, ".minecraft", "mods")
    for f in os.listdir(mods):  # replace the mod set, keep nothing stale
        os.replace(os.path.join(mods, f), os.path.join(mods, f + ".old")) if not f.endswith(".old") else None
    shutil.copyfile(jar, os.path.join(mods, "betapt.jar"))
    if modpack:
        for f in os.listdir(pack_mods): shutil.copyfile(os.path.join(pack_mods, f), os.path.join(mods, f))
    print("instance", name, "->", d)

make("BetaPT", "Beta PT", "Beta 1.7.3 with the path tracer", False)
make("BetaPTModpack", "Beta PT Modpack", "Path tracer + StationAPI, Apron, Aether, IC2, BuildCraft, RedPower and more (needs Java 21)", True)
