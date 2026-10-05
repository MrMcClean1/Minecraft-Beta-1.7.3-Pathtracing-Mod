#!/usr/bin/env python3
"""Checks every OpenGL shader compiles, before the game ever loads it: pastes in #include files the way
ShaderUtil does, then runs glslangValidator (GLSL 4.3 rules). Exit code 1 if any fails."""
import os, re, subprocess, sys, tempfile, shutil
root = os.path.join(os.path.dirname(__file__), "..", "src", "main", "resources", "assets", "betapt", "shaders")
glslang = shutil.which("glslangValidator") or os.path.expanduser("~/glslang/bin/glslangValidator")

def resolve(text, done):
    out = []
    for line in text.split("\n"):
        m = re.match(r'\s*#include "(.*)"', line)
        if m:
            if m.group(1) not in done:
                done.add(m.group(1))
                out.append(resolve(open(os.path.join(root, m.group(1)), encoding="utf-8").read(), done))
        elif not line.strip().startswith("#extension GL_GOOGLE_include_directive"):
            out.append(line)
    return "\n".join(out)

failed = 0
for dirpath, _, files in os.walk(root):
    for f in sorted(files):
        if not f.endswith((".comp", ".vert", ".frag")): continue
        src = resolve(open(os.path.join(dirpath, f), encoding="utf-8").read(), set())
        tmp = os.path.join(tempfile.gettempdir(), "betapt_check." + f.rsplit(".", 1)[1])
        open(tmp, "w", encoding="utf-8").write(src)
        r = subprocess.run([glslang, tmp], capture_output=True, text=True)
        if r.returncode != 0:
            failed += 1
            print(f"OpenGL shader {os.path.relpath(os.path.join(dirpath, f), root)} does not compile:")
            print("\n".join(l for l in r.stdout.splitlines() if "ERROR" in l))
sys.exit(1 if failed else 0)
