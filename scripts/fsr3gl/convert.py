# Converts AMD FidelityFX SDK v1.1.4 FSR 3.1 upscaler passes (Vulkan GLSL) into OpenGL GLSL for betapt.
# Run from a folder holding: ffx/ (git clone --branch v1.1.4 of GPUOpen-LibrariesAndSDKs/FidelityFX-SDK) and glslangValidator.
# Output: fsrgl/out/fsr3_*.comp -> copy to src/main/resources/assets/betapt/shaders/fsr3/
import re, os, subprocess, sys, glob
SDK='ffx/sdk'
GPU=f'{SDK}/include/FidelityFX/gpu'
OUT='fsrgl/out'; WORK='fsrgl/work'
os.makedirs(OUT, exist_ok=True); os.makedirs(f'{WORK}/fsr3upscaler', exist_ok=True)
GV=os.environ.get('GLSLANG','glslangValidator')

# 1. GL flavour of the resource callbacks
s=open(f'{GPU}/fsr3upscaler/ffx_fsr3upscaler_callbacks_glsl.h').read()
s=s.replace('#include "ffx_fsr3upscaler_resources.h"','#include "fsr3upscaler/ffx_fsr3upscaler_resources.h"')
s=re.sub(r'layout \(set = 0, binding = 100[01]\) uniform sampler s_\w+;\n','',s)
s=re.sub(r'set\s*=\s*0\s*,\s*','',s)
s=re.sub(r'\buniform\s+texture2D\b','uniform sampler2D',s)
s=re.sub(r'\buniform\s+utexture2D\b','uniform usampler2D',s)
s=re.sub(r'sampler2D\((\w+),\s*s_\w+\)',r'\1',s)
# luma history is an rgba16f texture (see ffx_fsr3upscaler.cpp), not rgba8
s=s.replace('FSR3UPSCALER_BIND_UAV_LUMA_HISTORY, rgba8)','FSR3UPSCALER_BIND_UAV_LUMA_HISTORY, rgba16f)')
s=s.replace(' /* app controlled format */)',', rgba16f)')
assert 'texture2D' not in s and 's_LinearClamp' not in s, [l for l in s.splitlines() if 'texture2D' in l or 's_Linear' in l]
open(f'{WORK}/fsr3upscaler/ffx_fsr3upscaler_callbacks_gl.h','w').write(s)

DEF=['-DFFX_GPU=1','-DFFX_GLSL=1','-DFFX_HALF=0','-DFFX_SPD_NO_WAVE_OPERATIONS=1',
     '-DFFX_FSR3UPSCALER_OPTION_UPSAMPLE_SAMPLERS_USE_DATA_HALF=0','-DFFX_FSR3UPSCALER_OPTION_ACCUMULATE_SAMPLERS_USE_DATA_HALF=0',
     '-DFFX_FSR3UPSCALER_OPTION_REPROJECT_SAMPLERS_USE_DATA_HALF=0','-DFFX_FSR3UPSCALER_OPTION_POSTPROCESSLOCKSTATUS_SAMPLERS_USE_DATA_HALF=0',
     '-DFFX_FSR3UPSCALER_OPTION_UPSAMPLE_USE_LANCZOS_TYPE=2','-DFFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE=0',
     '-DFFX_FSR3UPSCALER_OPTION_HDR_COLOR_INPUT=0','-DFFX_FSR3UPSCALER_OPTION_LOW_RESOLUTION_MOTION_VECTORS=1',
     '-DFFX_FSR3UPSCALER_OPTION_JITTERED_MOTION_VECTORS=0','-DFFX_FSR3UPSCALER_OPTION_INVERTED_DEPTH=0']
passes={}
for f in sorted(glob.glob(f'{SDK}/src/backends/vk/shaders/fsr3upscaler/*.glsl')):
    name=os.path.basename(f).replace('ffx_fsr3upscaler_','').replace('_pass.glsl','')
    if name in ('debug_view','autogen_reactive'): continue
    variants=[('',[])]
    if name=='accumulate': variants=[('',['-DFFX_FSR3UPSCALER_OPTION_APPLY_SHARPENING=0']),('_sharpen',['-DFFX_FSR3UPSCALER_OPTION_APPLY_SHARPENING=1'])]
    src=open(f).read().replace('fsr3upscaler/ffx_fsr3upscaler_callbacks_glsl.h','fsr3upscaler/ffx_fsr3upscaler_callbacks_gl.h')
    src=re.sub(r'#extension GL_EXT_samplerless_texture_functions : require\n','',src)
    src=re.sub(r'#extension GL_EXT_shader_image_load_formatted : require\n','',src)
    wf=f'{WORK}/{name}.comp'; open(wf,'w').write(src)
    for suf,extra in variants:
        r=subprocess.run([GV,'-E','-S','comp',f'-I{WORK}',f'-I{GPU}',f'-I{GPU}/fsr3upscaler',f'-I{GPU}/spd']+DEF+extra+[wf],capture_output=True,text=True)
        if r.returncode: print(name,'PREPROCESS FAIL',r.stdout[-2000:],r.stderr[-2000:]); continue
        o=r.stdout
        o=re.sub(r'#extension GL_GOOGLE_include_directive\s*:\s*require\n','',o)
        o=re.sub(r'#line .*\n','',o)
        o=re.sub(r'\s*#extension GL_EXT_shader_explicit_arithmetic_types : require\n','\n',o)
        o=re.sub(r'#pragma warning.*\n','',o)
        o=re.sub(r'\n\s*\n+','\n',o)
        head='// FidelityFX Super Resolution 3.1 upscaler, pass "%s", ported to OpenGL for betapt.\n// Generated from AMD FidelityFX SDK v1.1.4 (MIT licence, see FSR3-LICENSE.txt) by scripts/fsr3gl/convert.py\n'%(name+suf)
        o=o.replace('#version 450','#version 450\n'+head,1)
        out=f'{OUT}/fsr3_{name}{suf}.comp'; open(out,'w').write(o)
        v=subprocess.run([GV,'-S','comp',out],capture_output=True,text=True)
        print(name+suf, 'OK' if v.returncode==0 else 'VALIDATE FAIL\n'+v.stdout[-3000:], len(o))
        # binding table from the pass's own defines
        binds=re.findall(r'#define\s+FSR3UPSCALER_BIND_(SRV|UAV|CB)_(\w+)\s+(\d+)',src)
        passes[name+suf]=binds
import json; json.dump(passes,open(f'{OUT}/bindings.json','w'),indent=1)
