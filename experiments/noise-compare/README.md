# 3D vs 4D cloud noise comparison

- `noise-blind-test.html`: WebGL2 blind test, open in a browser. Random seed, random noise (main's 3D or this
  branch's calibrated 4D), guess which. Keys: 3, 4, space.
- `shots.py`: numpy port of both noises (float32, like the GPU) and generate.comp; renders a straight-up
  orthographic view. `python3 shots.py <3|4> <seed> out.png`
- `analysis.py`: distribution, blob and coverage-spread checks.
- `images/first5`: seeds 1-5, `sheet.png` shuffled, `sheet-key.txt` the answer.
- `images/more30`: seeds 101-130 and their stats.
