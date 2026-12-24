# Draws a voxel dump from run.py with the mod's mesh.vsh/mesh.fsh, opaque faces only, offscreen on Mesa. Faces and
# their depth byte are built here as mesh.comp does; Minecraft's cloud colour is white, the sky the reference's.
# python3 draw.py <dump> <size> <units> <out.png> eye=x,y,z pitch=deg yaw=deg fov=deg type=<json> storm=<override>
# The eye is in blocks, x/z from the field centre, y from the field bottom; pitch > 0 looks up.
import os, sys, json, math, ctypes as C
import numpy as np
from PIL import Image
from gl import *
REPO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
pre, SIZE, UNITS, out = sys.argv[1], int(sys.argv[2]), float(sys.argv[3]), sys.argv[4]
opt = dict(a.split("=") for a in sys.argv[5:])
SH = opt.get("shaders", os.path.join(REPO, "src/main/resources/assets/cloudedhorizons/shaders"))
eye = np.array([float(v) for v in opt.get("eye", "0,-5000,-3000").split(",")])  # blocks, y from field bottom
pitch = math.radians(float(opt.get("pitch", 60))); yaw = math.radians(float(opt.get("yaw", 0)))
fov = math.radians(float(opt.get("fov", 70)))
TYPE = opt.get("type", os.path.join(REPO, "run/client/cloudtypes/cumulonimbus.json"))
t = json.load(open(TYPE)); top = max(l["bottom"] + l["height"] for l in t["noiseLayers"])
L = int(256 / UNITS); VS = int(UNITS * 8)  # voxel size in blocks
solid = np.unpackbits(np.load(pre + ".npy"))[: L * SIZE * SIZE].reshape(L, SIZE, SIZE).astype(bool)  # [y][z][x]
pad = np.pad(solid, 1)
faces = []
CH = 32; nch = SIZE // CH
origin = int(-SIZE * VS / 2)
dirs = [(1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)]
ys, zs, xs = np.nonzero(solid)
# Opacity above each voxel in units of 256 level-0 voxels, as interpolate.comp; faces as mesh.comp.
abv = (np.cumsum(solid[::-1], 0)[::-1] - solid) * UNITS / 256.0
own = UNITS / 256.0
for d, (dx, dy, dz) in enumerate(dirs):
    nb = pad[ys + 1 + dy, zs + 1 + dz, xs + 1 + dx]
    m = ~nb
    x, y, z = xs[m], ys[m], zs[m]
    chunk = (z // CH) * nch + (x // CH)
    fx = (x % CH) | ((z % CH) << 5) | (y << 10) | (chunk << 18)
    a = abv[y, z, x] + (own if d == 3 else (0.0 if d == 2 else 0.5 * own))
    dep = np.round(np.clip(a, 0, 1) * 255).astype(np.int64)
    fy = d | (255 << 8) | (dep << 16) | (255 << 24)
    faces.append(np.stack([fx, fy], 1).astype(np.uint32))
faces = np.concatenate(faces)
chunks = np.array([[origin + (k % nch) * CH * VS, 0, origin + (k // nch) * CH * VS, VS] for k in range(nch * nch)],
                  np.int32)
fb = buf(faces.tobytes()); cb = buf(chunks.tobytes()); rows = np.zeros((4 * 256, 6), np.float32)  # CloudLodLevel.writeFaceRegions; no displacement
rows[:, 2:5] = [min(l["bottom"] for l in t["noiseLayers"]), top, float(opt.get("storm", t.get("storminess", 0)))]
db = buf(rows.tobytes())
glBindBufferBase(SSBO, 0, fb); glBindBufferBase(SSBO, 1, cb); glBindBufferBase(SSBO, 2, db)
W, H = 1000, 840
fbo = u(); glGenFramebuffers(1, C.byref(fbo)); glBindFramebuffer(0x8D40, fbo.value)
rb = u(); glGenRenderbuffers(1, C.byref(rb)); glBindRenderbuffer(0x8D41, rb.value)
glRenderbufferStorage(0x8D41, 0x8058, W, H); glFramebufferRenderbuffer(0x8D40, 0x8CE0, 0x8D41, rb.value)
dbuf = u(); glGenRenderbuffers(1, C.byref(dbuf)); glBindRenderbuffer(0x8D41, dbuf.value)
glRenderbufferStorage(0x8D41, 0x88F0, W, H); glFramebufferRenderbuffer(0x8D40, 0x821A, 0x8D41, dbuf.value)
assert glCheckFramebufferStatus(0x8D40) == 0x8CD5
glViewport(0, 0, W, H)
glClearColor(0x80 / 255, 0x9C / 255, 0xBF / 255, 1); glClear(0x4100)
glEnable(0x0B71); glDepthFunc(0x0203)  # depth test, LEQUAL
vao = u(); glGenVertexArrays(1, C.byref(vao)); glBindVertexArray(vao.value)
mb = u(); glGenBuffers(1, C.byref(mb)); glBindBuffer(0x8892, mb.value)
zero = np.zeros(4, np.uint32); glBufferData(0x8892, 16, zero.ctypes.data, 0x88E4)
glVertexAttribIPointer(0, 1, 0x1405, 4, None); glEnableVertexAttribArray(0); glVertexAttribDivisor(0, 1)
p = program_vf(SH + "/mesh.vsh", SH + "/mesh.fsh"); P = Prog(p); glUseProgram(p)
near, far = 4.0, 60000.0
fy_ = 1 / math.tan(fov / 2); asp = W / H
proj = np.array([[fy_ / asp, 0, 0, 0], [0, fy_, 0, 0], [0, 0, (far + near) / (near - far), 2 * far * near / (near - far)],
                 [0, 0, -1, 0]], np.float32)
fwd = np.array([math.sin(yaw) * math.cos(pitch), math.sin(pitch), math.cos(yaw) * math.cos(pitch)])
right = np.cross(fwd, [0, 1, 0]); right /= np.linalg.norm(right); up = np.cross(right, fwd)
view = np.eye(4, dtype=np.float32); view[0, :3] = right; view[1, :3] = up; view[2, :3] = -fwd
glUniformMatrix4fv(P.uProj, 1, 1, np.ascontiguousarray(proj).ctypes.data)
glUniformMatrix4fv(P.uView, 1, 1, np.ascontiguousarray(view).ctypes.data)
cb_ = np.floor(eye).astype(int)
glUniform3i(P.uCameraBlock, *[int(v) for v in cb_]); glUniform3f(P.uCameraFraction, *(eye - cb_))
glUniform3f(P.uColour, 1, 1, 1);
glDrawArrays(4, 0, len(faces) * 6); glFinish()
px = np.zeros((H, W, 4), np.uint8); glReadPixels(0, 0, W, H, 0x1908, 0x1401, px.ctypes.data)
Image.fromarray(px[::-1, :, :3]).save(out)
print("faces", len(faces))
