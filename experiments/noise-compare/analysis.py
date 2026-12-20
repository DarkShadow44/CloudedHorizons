"""Checks run on top of shots.py. Run from this folder: python3 analysis.py"""
import re

import numpy as np
from scipy import ndimage, stats

from shots import snoise3, snoise4

# 1. Value distribution of both noises over random positions, and the default.json sum.
r = np.random.default_rng(0)
p = r.uniform(0, 280, (400000, 4)).astype(np.float32)
a = snoise3(p[:, :3])
b = snoise4(p)
a2 = snoise3(p[:, :3] * 5 + 17)
b2 = snoise4(np.concatenate([p[:, :3] * 5 + 17, p[:, 3:]], 1))
for c in [0.1, 0.3, 0.5, 0.6, 0.7, 0.8]:
    print('P(n>%.1f) 3d %.3f 4d %.3f' % (c, (a > c).mean(), (b > c).mean()))
print('std 3d %.3f 4d %.3f max 3d %.3f 4d %.3f' % (a.std(), b.std(), a.max(), b.max()))
print('config sum>0: 3d %.3f 4d %.3f' % (((a - 0.5 + 0.5 * a2) > 0).mean(), ((b - 0.5 + 0.5 * b2) > 0).mean()))

# 2. Blob count, blob size and feature size of the first 5 seeds (needs the .npy masks from shots.py).
try:
    for m in (3, 4):
        sizes, counts, corr = [], [], []
        for s in range(1, 6):
            c = np.load(f'images/first5/d{m}_{s}.npy')
            lab, n = ndimage.label(c)
            sizes.append(np.median(np.bincount(lab.ravel())[1:]))
            counts.append(n)
            f = c - c.mean()
            F = np.fft.fft2(f)
            ac = np.real(np.fft.ifft2(F * np.conj(F)))
            ac /= ac[0, 0]
            rr = np.arange(1, 60)
            v = np.array([(ac[k, 0] + ac[0, k] + ac[k, k] + ac[k, -k]) / 4 for k in rr])
            corr.append(rr[np.argmax(v < 0.5)])
        print(f'{m}D blobs {np.mean(counts):.0f} median blob columns {np.mean(sizes):.0f} '
              f'autocorr half-width {np.mean(corr):.1f}')
except FileNotFoundError:
    print('skipping blob stats: rerun shots.py for seeds 1-5 into images/first5 to get the .npy masks')

# 3. Coverage spread over the 30 extra seeds.
d = {3: [], 4: []}
for line in open('images/more30/stats.txt'):
    m = re.match(r'(\d) (\d+) opaque voxels ([\d.]+) covered columns ([\d.]+) translucent voxels [\d.]+ '
                 r'mean thickness ([\d.]+)', line)
    d[int(m[1])].append((float(m[3]), float(m[4]), float(m[5])))
for k in (3, 4):
    x = np.array(d[k])
    print(f'{k}D n={len(x)} coverage mean {x[:, 1].mean():.3f} std {x[:, 1].std(ddof=1):.3f} '
          f'min {x[:, 1].min():.3f} max {x[:, 1].max():.3f} thickness {x[:, 2].mean():.1f}')
c3 = np.array(d[3])[:, 1]
c4 = np.array(d[4])[:, 1]
print('Levene p', stats.levene(c3, c4).pvalue, 't-test p', stats.ttest_ind(c3, c4).pvalue)

# 4. Is the spread in the noise itself? Coverage of raw noise over field-sized windows (10 x 0.32 x 10 units).
r = np.random.default_rng(2)
g = np.stack(np.meshgrid(np.linspace(0, 10, 64), np.linspace(0, 0.32, 4), np.linspace(0, 10, 64), indexing='ij'),
             -1).reshape(-1, 3)
cov3 = [(snoise3(g + r.uniform(0, 289, 3)) > 0.5).mean() for _ in range(60)]
cov4 = []
for _ in range(60):
    o = r.uniform(0, 289, 4)
    cov4.append((snoise4(np.concatenate([g + o[:3], np.full((len(g), 1), o[3])], 1)) > 0.5).mean())
print('window P(n>0.5) std 3d %.4f 4d %.4f' % (np.std(cov3, ddof=1), np.std(cov4, ddof=1)))
