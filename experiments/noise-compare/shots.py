import sys
import numpy as np
from PIL import Image

def mod289(x): return x - np.floor(x * (1.0 / 289.0)) * 289.0
def permute(x): return mod289(((x * 34.0) + 10.0) * x)
def tis(r): return 1.79284291400159 - 0.85373472095314 * r
def step(edge, x): return (x >= edge).astype(np.float32)

def snoise3(v):  # v: (N,3)
    v = v.astype(np.float32)
    C = np.array([1/6, 1/3], np.float32)
    i = np.floor(v + (v.sum(1, keepdims=True) * C[1]))
    x0 = v - i + i.sum(1, keepdims=True) * C[0]
    g = step(x0[:, [1, 2, 0]], x0)
    l = 1.0 - g
    i1 = np.minimum(g, l[:, [2, 0, 1]])
    i2 = np.maximum(g, l[:, [2, 0, 1]])
    x1 = x0 - i1 + C[0]
    x2 = x0 - i2 + C[1]
    x3 = x0 - 0.5
    i = mod289(i)
    z = lambda k: np.stack([np.zeros(len(v), np.float32), i1[:, k], i2[:, k], np.ones(len(v), np.float32)], 1)
    p = permute(permute(permute(i[:, 2:3] + z(2)) + i[:, 1:2] + z(1)) + i[:, 0:1] + z(0))
    n_ = np.float32(0.142857142857)
    ns = np.array([2 * n_, 0.5 * n_ - 1.0, n_], np.float32)  # n_ * D.wyz - D.xzx
    j = p - 49.0 * np.floor(p * ns[2] * ns[2])
    x_ = np.floor(j * ns[2])
    y_ = np.floor(j - 7.0 * x_)
    x = x_ * ns[0] + ns[1]
    y = y_ * ns[0] + ns[1]
    h = 1.0 - np.abs(x) - np.abs(y)
    b0 = np.stack([x[:, 0], x[:, 1], y[:, 0], y[:, 1]], 1)
    b1 = np.stack([x[:, 2], x[:, 3], y[:, 2], y[:, 3]], 1)
    s0 = np.floor(b0) * 2.0 + 1.0
    s1 = np.floor(b1) * 2.0 + 1.0
    sh = -step(h, 0.0 * h)  # step(h, 0) = 0 >= h
    a0 = b0[:, [0, 2, 1, 3]] + s0[:, [0, 2, 1, 3]] * sh[:, [0, 0, 1, 1]]
    a1 = b1[:, [0, 2, 1, 3]] + s1[:, [0, 2, 1, 3]] * sh[:, [2, 2, 3, 3]]
    P = [np.stack([a0[:, 0], a0[:, 1], h[:, 0]], 1), np.stack([a0[:, 2], a0[:, 3], h[:, 1]], 1),
         np.stack([a1[:, 0], a1[:, 1], h[:, 2]], 1), np.stack([a1[:, 2], a1[:, 3], h[:, 3]], 1)]
    X = [x0, x1, x2, x3]
    total = 0.0
    for pk, xk in zip(P, X):
        pk = pk * tis((pk * pk).sum(1))[:, None]
        m = np.maximum(0.5 - (xk * xk).sum(1), 0.0)
        m = m * m
        total = total + m * m * (pk * xk).sum(1)
    return 105.0 * total

def grad4(j, ip):
    pxyz = np.floor(((j[:, None] * ip[:3]) % 1.0) * 7.0) * ip[2] - 1.0
    pw = 1.5 - np.abs(pxyz).sum(1)
    p = np.concatenate([pxyz, pw[:, None]], 1)
    s = (p < 0.0).astype(np.float32)
    p[:, :3] = p[:, :3] + (s[:, :3] * 2.0 - 1.0) * s[:, 3:4]
    return p

def simplex4(v):
    v = v.astype(np.float32)
    C = np.array([0.138196601125011, 0.276393202250021, 0.414589803375032, -0.447213595499958], np.float32)
    F4 = 0.309016994374947451
    i = np.floor(v + v.sum(1, keepdims=True) * F4)
    x0 = v - i + i.sum(1, keepdims=True) * C[0]
    isX = step(x0[:, [1, 2, 3]], x0[:, [0, 0, 0]])
    isYZ = step(x0[:, [2, 3, 3]], x0[:, [1, 1, 2]])
    i0 = np.zeros_like(v)
    i0[:, 0] = isX.sum(1)
    i0[:, 1:] = 1.0 - isX
    i0[:, 1] += isYZ[:, 0] + isYZ[:, 1]
    i0[:, 2:] += 1.0 - isYZ[:, :2]
    i0[:, 2] += isYZ[:, 2]
    i0[:, 3] += 1.0 - isYZ[:, 2]
    i3 = np.clip(i0, 0, 1)
    i2 = np.clip(i0 - 1, 0, 1)
    i1 = np.clip(i0 - 2, 0, 1)
    x1 = x0 - i1 + C[0]
    x2 = x0 - i2 + C[1]
    x3 = x0 - i3 + C[2]
    x4 = x0 + C[3]
    i = mod289(i)
    j0 = permute(permute(permute(permute(i[:, 3]) + i[:, 2]) + i[:, 1]) + i[:, 0])
    o = np.ones(len(v), np.float32)
    z = lambda k: np.stack([i1[:, k], i2[:, k], i3[:, k], o], 1)
    j1 = permute(permute(permute(permute(i[:, 3:4] + z(3)) + i[:, 2:3] + z(2)) + i[:, 1:2] + z(1)) + i[:, 0:1] + z(0))
    ip = np.array([1 / 294, 1 / 49, 1 / 7, 0.0], np.float32)
    P = [grad4(j0, ip)] + [grad4(j1[:, k], ip) for k in range(4)]
    X = [x0, x1, x2, x3, x4]
    total = 0.0
    for pk, xk in zip(P, X):
        pk = pk * tis((pk * pk).sum(1))[:, None]
        m = np.maximum(0.57 - (xk * xk).sum(1), 0.0)
        m = m * m
        total = total + m * m * (pk * xk).sum(1)
    return 60.1 * total

def snoise4(v):
    n = simplex4(np.concatenate([v[:, :3] * 1.15, v[:, 3:4]], 1))
    return 1.8 * n / (1.0 + 0.8 * np.abs(n))

LAYERS_CFG = [((50, 100, 50), 1.0, -0.5), ((10, 10, 10), 0.5, 0.0)]
CUTOFF, SOFT = 0.0, 0.1
N, L = 512, 32

def field(mode, seed):
    rng = np.random.default_rng(seed)
    off = rng.uniform(0, 289, 4)
    xs, zs = np.meshgrid(np.arange(N) - 256 + 0.5, np.arange(N) - 256 + 0.5, indexing="xy")
    out = np.zeros((L, N, N), np.float32)
    for y in range(L):
        c = np.stack([xs.ravel(), np.full(N * N, y + 0.5), zs.ravel()], 1)
        noise = 0.0
        for scale, mul, offs in LAYERS_CFG:
            p = c / np.array(scale) + off[:3]
            if mode == 3:
                n = snoise3(p)
            else:
                n = snoise4(np.concatenate([p, np.full((len(p), 1), off[3])], 1))
            noise = noise + n * mul + offs
        op = np.where(noise > CUTOFF, 1.0, np.clip((noise - (CUTOFF - SOFT)) / SOFT, 0, 1))
        out[y] = op.reshape(N, N)
    return out

def render(f):
    # straight up from below, orthographic: bottom faces, translucent once per voxel
    sky = np.array([187, 209, 255], np.float32) / 255.0
    col = np.zeros((N, N, 3))
    T = np.ones((N, N))
    for y in range(L):
        a = f[y].astype(np.float32)
        light = 0.88 + 0.12 * (lambda t: t * t * (3 - 2 * t))(y / L)
        opaque = a > 254.5 / 255
        add = np.where(opaque, 1.0, a) * T
        col += add[..., None] * light
        T = np.where(opaque, 0.0, T * (1.0 - a))
    col += T[..., None] * sky
    return (np.clip(col, 0, 1) * 255).astype(np.uint8)

if __name__ == "__main__":
    mode, seed, path = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
    f = field(mode, seed)
    Image.fromarray(render(f)).save(path)
    cols = (f > 254.5 / 255).any(0)
    print(mode, seed, "opaque voxels %.3f" % (f > 254.5 / 255).mean(), "covered columns %.3f" % cols.mean(),
          "translucent voxels %.3f" % ((f > 0) & (f < 254.5 / 255)).mean(),
          "mean thickness %.1f" % ((f > 254.5 / 255).sum(0)[cols].mean()))
    np.save(path.replace(".png", ".npy"), cols)
