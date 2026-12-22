# Renders the reference comparison: nimbostratus, stratus and cumulonimbus (from below and above) next to the
# reference mod's screenshots in the repository root. Writes compare.png; the dumps and views go to out/.
# python3 compare.py [fade=<distanceFade in level-0 voxels>]
import os, sys, subprocess
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(HERE, "..", ".."))
TYPES = os.path.join(REPO, "run/client/cloudtypes")
opt = dict(a.split("=") for a in sys.argv[1:])
FADE = opt.get("fade", "280")
OUT = os.path.join(HERE, "out")
os.makedirs(OUT, exist_ok=True)
BELOW_FAR = ["eye=0,-8000,-4500", "pitch=68", "fov=60"]
BELOW = ["eye=0,-4500,-3500", "pitch=62"]
ABOVE = ["eye=0,8000,-4800", "pitch=-60"]
# Type, storminess override (stratus.json's was changed from the reference's 0.4), views: (name, camera).
CASES = [
    ("nimbostratus", None, [("below", BELOW_FAR)]),
    ("stratus", "0.4", [("below", BELOW_FAR)]),
    ("cumulonimbus", None, [("below", BELOW), ("above", ABOVE)]),
]
REFERENCE = {
    "nimbostratus_below": "nimbostratus_their.png",
    "stratus_below": "stratus_theirs.png",
    "cumulonimbus_below": "full_theirs.png",
    "cumulonimbus_above": "their_above.png",
}


def run(script, *args):
    subprocess.run([sys.executable, os.path.join(HERE, script), *args], check=True, cwd=HERE)


pairs = []
for name, storm, views in CASES:
    type_json = os.path.join(TYPES, name + ".json")
    dump = os.path.join(OUT, name)
    run("run.py", dump, "size=720", "fade=" + FADE, "seed=12.5,190.2,77.7", "type=" + type_json)
    for view, camera in views:
        png = os.path.join(OUT, "%s_%s.png" % (name, view))
        extra = ["storm=" + storm] if storm else []
        run("draw.py", dump, "720", "2", png, "type=" + type_json, *camera, *extra)
        pairs.append((png, os.path.join(REPO, REFERENCE["%s_%s" % (name, view)])))

W = 440
rows = []
for ours, theirs in pairs:
    ims = [Image.open(p).convert("RGB") for p in (ours, theirs) if os.path.exists(p)]
    rows.append([im.resize((W, int(im.height * W / im.width))) for im in ims])
h = max(im.height for row in rows for im in row)
sheet = Image.new("RGB", (4 * W + 18, ((len(rows) + 1) // 2) * (h + 6)), "black")
for k, row in enumerate(rows):
    for j, im in enumerate(row):
        sheet.paste(im, (((k % 2) * 2 + j) * (W + 6), (k // 2) * (h + 6)))
sheet.save(os.path.join(HERE, "compare.png"))
print("compare.png: ours left, theirs right, per pair")
