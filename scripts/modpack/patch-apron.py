#!/usr/bin/env python3
"""Apron 3.5.0 crashes at start in this pack: StationAPI's early start-up makes the mixin system read Apron's
per-mod "compat" mixin configs before Apron has worked out which old mods are installed, and those configs are
"required", so a fix for a mod that isn't installed (ExtraBuildcraftPipes, NetherCraft...) is fatal.
This writes a patched copy (apron-3.5.0-betapt.jar): every *compat* mixin config becomes optional and keeps only
the fixes for mods in this pack (IndustrialCraft 2, BuildCraft, RedPower, Equivalent Exchange, Twilight Forest). Apron is MIT licensed; the copy stays local.
With --server it also fixes a server start crash: Apron's StationAPI layer reads a client-only accessor
(TranslationStorageAccessor) when translations load, so the server copy applies that accessor on both sides.
Usage: patch-apron.py <apron jar> <output jar> [--server]"""
import io, json, sys, zipfile

src, out = sys.argv[1], sys.argv[2]
server = "--server" in sys.argv
KEEP = ("ic2", "buildcraft", "redpower", "eqex", "twilightforest")  # not "aether": those fix the old jar-mod Aether, this pack uses the StationAPI one

def rewrite(data, name, change):
    zin, buf = zipfile.ZipFile(io.BytesIO(data)), io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            content = zin.read(item.filename)
            if item.filename == name: content = change(content)
            zout.writestr(item, content)
    return buf.getvalue()

def fix_mixins(raw):
    cfg = json.loads(raw)
    cfg["required"] = False
    for side in ("mixins", "client", "server"):
        cfg[side] = [m for m in cfg.get(side, []) if any("." + k + "." in "." + m for k in KEEP)]
    return json.dumps(cfg, indent=2).encode()

def fix_nested(data):
    zin = zipfile.ZipFile(io.BytesIO(data))
    for n in zin.namelist():
        if n.endswith(".mixins.json") and "compat" in n:
            data = rewrite(data, n, fix_mixins)
    return data

outer = open(src, "rb").read()
names = [n for n in zipfile.ZipFile(io.BytesIO(outer)).namelist() if n.startswith("META-INF/jars/") and "compat" in n and n.endswith(".jar")]
for n in names:
    outer = rewrite(outer, n, fix_nested)

def common_accessor(raw):
    cfg = json.loads(raw)
    acc = "client.modloader.TranslationStorageAccessor"
    if acc in cfg.get("client", []):
        cfg["client"].remove(acc)
        cfg["mixins"].append(acc)
    return json.dumps(cfg, indent=2).encode()

if server:
    ml = next(n for n in zipfile.ZipFile(io.BytesIO(outer)).namelist() if n.startswith("META-INF/jars/modloader-")
              and n.endswith(".jar") and "compat" not in n and "stapi" not in n)
    outer = rewrite(outer, ml, lambda d: rewrite(d, "modloader.mixins.json", common_accessor))
open(out, "wb").write(outer)
print("wrote", out)
