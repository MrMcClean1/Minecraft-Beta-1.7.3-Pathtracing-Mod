#!/usr/bin/env python3
"""Makes BetaPT-PBR-test.zip: a small LabPBR test pack for Beta's terrain.png (terrain_s.png and
terrain_n.png only; Beta takes everything else from the default textures). Bumps come from each
texture's own brightness; a few blocks are made shiny so reflections and metals can be checked.
Usage: make-pbr-test-pack.py <minecraft client jar> <output zip>"""
import io, sys, zipfile
from PIL import Image

jar, out = sys.argv[1], sys.argv[2]
terrain = Image.open(io.BytesIO(zipfile.ZipFile(jar).read("terrain.png"))).convert("RGBA")
W, H = terrain.size
T = W // 16
px = terrain.load()
lum = [[(0.2126 * px[x, y][0] + 0.7152 * px[x, y][1] + 0.0722 * px[x, y][2]) / 255 for x in range(W)] for y in range(H)]

# tile -> (smoothness 0..1, F0 byte: 0..229 dielectric, 230 iron, 231 gold; glow 0..1 or None)
SHINY = {1: (0.35, 10, None), 4: (0.2, 10, None), 22: (0.8, 230, None), 23: (0.85, 231, None),
         24: (0.9, 45, None), 37: (0.8, 12, None), 49: (0.95, 10, None), 105: (0.1, 10, 0.8)}

n_img, s_img = Image.new("RGBA", (W, H)), Image.new("RGBA", (W, H))
n_px, s_px = n_img.load(), s_img.load()
for y in range(H):
    for x in range(W):
        tx, ty = x // T * T, y // T * T
        h = lambda dx, dy: lum[ty + (y - ty + dy) % T][tx + (x - tx + dx) % T]  # wraps inside the tile
        gx, gy = h(1, 0) - h(-1, 0), h(0, 1) - h(0, -1)
        nx, ny, nz = -gx * 2.0, -gy * 2.0, 1.0
        l = (nx * nx + ny * ny + nz * nz) ** 0.5
        # LabPBR: red = right, green = down (DirectX), blue = AO (none), alpha = height
        n_px[x, y] = (round((nx / l * 0.5 + 0.5) * 255), round((ny / l * 0.5 + 0.5) * 255), 255, round(lum[y][x] * 255))
        smooth, f0, glow = SHINY.get((y // T) * 16 + x // T, (0.0, 10, None))
        s_px[x, y] = (round(smooth * 255), f0, 0, 255 if glow is None else round(glow * 254))

with zipfile.ZipFile(out, "w") as z:
    for name, img in (("terrain_n.png", n_img), ("terrain_s.png", s_img)):
        b = io.BytesIO(); img.save(b, "PNG"); z.writestr(name, b.getvalue())
    z.writestr("pack.txt", "BetaPT LabPBR test\nbumps + shiny metal, glass, stone")
print("wrote", out)
