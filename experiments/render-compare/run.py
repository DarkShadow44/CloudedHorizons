# Runs the mod's generate.comp + combine.comp on Mesa for one LOD level centred on the camera, and saves the
# opaque voxels (<out>.npy, bit-packed [y][z][x]) for draw.py.
# python3 run.py <out> [key=value ...]
import os, sys, struct, json, ctypes as C
import numpy as np
from gl import *

REPO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
OUT = sys.argv[1]
opt = dict(a.split("=") for a in sys.argv[2:])
SH = opt.get("shaders", os.path.join(REPO, "src/main/resources/assets/cloudedhorizons/shaders"))
TYPE = opt.get("type", os.path.join(REPO, "run/client/cloudtypes/cumulonimbus.json"))
UNITS = float(opt.get("units", 2))      # level voxel size in level-0 voxels
SIZE = int(opt.get("size", 768))        # columns per side
RADIUS = float(opt.get("radius", 700))  # render distance, level-0 voxels
FADE = float(opt.get("fade", 350))      # distanceFade, level-0 voxels
DROP = float(opt.get("drop", 104))      # region drop-off, level-0 voxels
REGION = float(opt.get("region", 6722)) # region size, level-0 voxels
SEED = [float(x) for x in opt.get("seed", "101.3,47.9,200.1").split(",")]
TIME = float(opt.get("time", 0.0))

t = json.load(open(TYPE))
layers = t["noiseLayers"]
layers_b = b"".join(struct.pack("12f", l["scaleX"], l["scaleY"], l["scaleZ"], 0, l["multiplier"], l["offset"], 0, 0,
                                l["bottom"], l["height"], l["fadeBottom"], l["fadeTop"]) for l in layers)
bottom = min(l["bottom"] for l in layers); top = max(l["bottom"] + l["height"] for l in layers)
type_b = struct.pack("4f4i", t["cutoff"], bottom, top, 0, 0, len(layers), 0, 0)
half = REGION / 2

LAYERS = int(256 / UNITS)
origin = -SIZE * UNITS / 2  # level-0 voxels, field centred on the origin (camera)
# Region map: primary 0, secondary none, weight by distance to the region's edge (resolve.comp).
c = origin + (np.arange(SIZE) + 0.5) * UNITS
X, Z = np.meshgrid(c, c, indexing="xy")  # [z, x]
edge = np.minimum(np.minimum(X + half, half - X), np.minimum(Z + half, half - Z))
weight = np.clip(edge / max(DROP, 1e-6), 0, 1)
entry = (0 | (255 << 8) | (np.round(weight * 65535).astype(np.uint32) << 16)).astype(np.uint32)

regmap = tex(TEX2D); glTexStorage2D(TEX2D, 1, R32UI, SIZE, SIZE)
glPixelStorei(0x0CF5, 1)
glTexSubImage2D(TEX2D, 0, 0, 0, SIZE, SIZE, 0x8D94, 0x1405, np.ascontiguousarray(entry).ctypes.data)  # RED_INTEGER, UINT
# The region's noise tiles (CloudNoiseTiles.update): the region has not moved, so its coordinates are the world's.
TILE, PER_ROW = 32, 32
RG16F = 0x822F
first = -SIZE // 2  # world voxel of the level's voxel 0
x0, x1 = max(first, int(np.floor(-half / UNITS))), min(first + SIZE, int(np.ceil(half / UNITS)))
tile0, count = x0 // TILE, (x1 - 1) // TILE - x0 // TILE + 1
rows = (count * count + PER_ROW - 1) // PER_ROW
region_b = struct.pack("4f4i4i", -half, -half, half, half, 0, first, first, count, tile0, tile0, count, 0)
requests = b"".join(struct.pack("4i", tile0 + k % count, tile0 + k // count, k, 0) for k in range(count * count))
slots = struct.pack("%di" % (count * count), *range(count * count))

def bias(y):  # CloudLodLevel.uploadBias
    centre = (y + 0.5) * UNITS
    if centre < bottom or centre > top:
        return -1000.0
    total = -t["cutoff"]
    for l in layers:
        above, below = centre - l["bottom"], l["bottom"] + l["height"] - centre
        if above < 0 or below < 0:
            continue
        fade = min(1.0, above / max(l["fadeBottom"], 1e-6), below / max(l["fadeTop"], 1e-6))
        total += l["offset"] - (1 - fade) * (abs(l["multiplier"]) + max(l["offset"], 0))
    return total

noise = tex(TEX3D); glTexStorage3D(TEX3D, 1, RG16F, PER_ROW * TILE, rows * TILE, LAYERS)
vox = tex(TEX3D); glTexStorage3D(TEX3D, 1, R8, SIZE, SIZE, LAYERS)
for binding, data in enumerate([layers_b, type_b, region_b, requests]):
    glBindBufferBase(SSBO, binding, buf(data))

g = program(SH + "/generate.comp", SH + "/noise.glsl"); G = Prog(g)
glBindImageTexture(0, noise, 0, 1, 0, 0x88B9, RG16F)
glUseProgram(g)
glUniform3f(G.uSeedOffset, *SEED); glUniform1f(G.uVoxelUnits, UNITS)
glDispatchCompute(TILE // 8, TILE // 8 * count * count, LAYERS // 4)
glMemoryBarrier(0xFFFFFFFF)

ip = program(SH + "/combine.comp"); I = Prog(ip)
glBindBufferBase(SSBO, 3, buf(slots))
glBindBufferBase(SSBO, 4, buf(struct.pack("%df" % LAYERS, *[bias(y) for y in range(LAYERS)])))
glBindImageTexture(0, noise, 0, 1, 0, 0x88B8, RG16F)
glBindImageTexture(2, vox, 0, 1, 0, 0x88B9, R8)
glBindImageTexture(4, regmap, 0, 0, 0, 0x88B8, R32UI)
glUseProgram(ip)
glUniform2f(I.uRotation, float(np.cos(TIME)), float(np.sin(TIME)))
glUniform1f(I.uSoftness, 0.0); glUniform2i(I.uOffset, 0, 0); glUniform2i(I.uWrap, 0, 0)
glUniform1i(I.uSize, SIZE); glUniform1i(I.uLayers, LAYERS)
glUniform2f(I.uFadeCentre, SIZE / 2, SIZE / 2); glUniform1f(I.uFadeEnd, RADIUS / UNITS)
glUniform1f(I.uFadeWidth, max(1e-6, FADE / UNITS)); glUniform1f(I.uThinning, float(opt.get('thin', 1.5)))
glDispatchCompute(SIZE // 8, SIZE // 8, 1)
glMemoryBarrier(0xFFFFFFFF); glFinish()

data = np.zeros((LAYERS, SIZE, SIZE), np.uint8)  # [y][z][x]
glBindTexture(TEX3D, vox); glPixelStorei(0x0D05, 1)
glGetTexImage(TEX3D, 0, 0x1903, 0x1401, data.ctypes.data)  # RED, UNSIGNED_BYTE
op = data.astype(np.float32) / 255.0
# Beyond the render distance nothing is drawn (mesh.comp); voxels with any opacity count as drawn.
d = np.hypot(X, Z)
solid = (data > 127) & (d < RADIUS)[None]
np.save(OUT + ".npy", np.packbits(solid))
print("%s: coverage %.2f, %d layers, %s" % (OUT, solid.any(0)[d < RADIUS].mean(), LAYERS, glGetString(0x1F01).decode()))
