"""Generates the FreeRaven launcher icon from one layer list.

Writes the adaptive-icon layers (background, foreground, monochrome) as Android vectors,
an SVG master and PNG previews, so every copy matches.

    python tools/make_icon.py            # write the icon
    python tools/make_icon.py --sheet    # a contact sheet of every variant (tools/icon/variants.png)
"""
import math
import os
import sys

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
OUT = os.path.join(ROOT, "tools", "icon")

# ---------------------------------------------------------------- shapes (108 x 108 canvas)
# Segments: ("M", x, y) ("L", x, y) ("Q", cx, cy, x, y) ("C", ax, ay, bx, by, x, y) ("Z",)

# A raven perched on a branch, facing right: heavy beak, shaggy throat, wedge tail.
RAVEN = [
    ("M", 80.5, 37.2),                       # beak tip
    ("Q", 74, 39.6, 66.5, 40.2),             # lower mandible back to the gape
    ("L", 65.2, 43.0), ("L", 66.4, 44.6),    # throat hackles
    ("L", 64.3, 45.6), ("L", 65.4, 47.6),
    ("L", 63.2, 48.4), ("L", 63.9, 50.8),
    ("C", 67.0, 57.0, 64.5, 67.0, 57.0, 72.6),  # full breast and belly
    ("C", 52.5, 75.0, 48.8, 77.6, 45.6, 80.2),  # under the tail
    ("L", 41.0, 86.0),                       # tail tip
    ("L", 37.6, 79.6),
    ("L", 35.0, 77.2),                       # wing tips
    ("C", 33.0, 63.0, 38.5, 47.5, 50.0, 37.8),  # back over the folded wing
    ("C", 52.0, 33.2, 54.0, 29.2, 57.8, 27.0),  # nape
    ("C", 61.5, 25.0, 65.3, 25.6, 67.6, 28.6),  # crown to forehead
    ("C", 72.5, 30.0, 77.8, 32.6, 80.5, 37.2),  # heavy, slightly hooked beak
    ("Z",),
]
# The folded wing, a slightly lighter shape on the body.
WING = [  # a slim sheen along the folded wing's edge (ravens have a blue-green gloss)
    ("M", 51.5, 41.0),
    ("C", 59.5, 48.0, 59.5, 62.0, 52.0, 69.0),
    ("C", 47.5, 73.0, 42.0, 75.6, 36.4, 77.0),
    ("C", 42.5, 74.0, 48.0, 70.5, 51.0, 66.5),
    ("C", 56.0, 60.0, 56.5, 48.5, 51.5, 41.0),
    ("Z",),
]
LEGS = [
    ("M", 52.0, 72.0), ("L", 53.6, 72.0), ("L", 54.4, 81.0), ("L", 52.8, 81.0), ("Z",),
    ("M", 48.4, 74.6), ("L", 50.0, 74.6), ("L", 50.2, 81.0), ("L", 48.6, 81.0), ("Z",),
]
BRANCH = [
    ("M", 31.0, 80.4), ("C", 45.0, 79.6, 62.0, 79.4, 77.0, 81.2),
    ("C", 77.8, 81.4, 77.8, 83.2, 77.0, 83.3),
    ("C", 62.0, 82.4, 45.0, 82.8, 31.0, 83.4),
    ("C", 30.0, 83.3, 30.0, 80.5, 31.0, 80.4), ("Z",),
]
EYE = (64.0, 31.8, 1.05)


def circle(cx, cy, r):
    k = 0.5523 * r
    return [("M", cx + r, cy), ("C", cx + r, cy + k, cx + k, cy + r, cx, cy + r),
            ("C", cx - k, cy + r, cx - r, cy + k, cx - r, cy), ("C", cx - r, cy - k, cx - k, cy - r, cx, cy - r),
            ("C", cx + k, cy - r, cx + r, cy - k, cx + r, cy), ("Z",)]


def spark(cx, cy, r):
    k = r * 0.16
    return [("M", cx, cy - r), ("Q", cx + k, cy - k, cx + r, cy), ("Q", cx + k, cy + k, cx, cy + r),
            ("Q", cx - k, cy + k, cx - r, cy), ("Q", cx - k, cy - k, cx, cy - r), ("Z",)]


def transform(segs, s, dx, dy, px=54, py=54):
    out = []
    for seg in segs:
        k, v = seg[0], seg[1:]
        out.append((k,) + tuple(((px if i % 2 == 0 else py) + (c - (px if i % 2 == 0 else py)) * s + (dx if i % 2 == 0 else dy))
                                for i, c in enumerate(v)))
    return out


# ---------------------------------------------------------------- variants
NIGHT = [(0, "#0F3D36"), (0.6, "#0B2E29"), (0.78, "#041411"), (1, "#000000")]  # moon halo fading to black
MOON = [(0, "#B8FFF2"), (0.55, "#5CE8D0"), (1, "#22B9A2")]
SKY = [(0, "#4DF0D4"), (1, "#0A7F6E")]


def bird(s=1.0, dx=0.0, dy=0.0, color="#000000", wing="#12332E", eye="#6FD9C6"):
    t = lambda p: transform(p, s, dx, dy)
    ex, ey, er = EYE
    layers = [("path", t(BRANCH), color), ("path", t(LEGS), color), ("path", t(RAVEN), color)]
    if wing:
        layers.append(("path", t(WING), wing))
    if eye:
        layers.append(("path", t(circle(ex, ey, er)), eye))
    return layers


VARIANTS = {
    # Raven in front of a glowing moon on a night background.
    "moon": dict(
        background=[("rect", None, ("radial", 54.5, 51.5, 46, NIGHT))],
        foreground=[("path", circle(55, 52, 27.5), ("radial", 49, 44, 34, MOON))] + bird(0.86, -1.0, -0.5),
        # Themed icons: Android tints this one-colour layer, so it must be the raven itself.
        mono=[(k, segs, "#FFFFFF") for k, segs, _ in bird(0.86, -1.0, -0.5, wing=None, eye=None)],
    ),
    # Black raven on a teal gradient.
    "teal": dict(
        background=[("rect", None, ("linear", 20, 14, 92, 98, SKY))],
        foreground=bird(0.86, -1.5, -1.0, wing="#0F3A33", eye="#8FEBDA"),
        mono=None,
    ),
}


# ---------------------------------------------------------------- Android vectors and SVG
def num(v):
    return f"{v:.2f}".rstrip("0").rstrip(".")


def path_data(segs):
    return " ".join(s[0] + ",".join(num(v) for v in s[1:]) for s in segs)


def vec_fill(fill):
    if isinstance(fill, str):
        return f' android:fillColor="{fill}"', ""
    if fill[0] == "linear":
        _, x1, y1, x2, y2, stops = fill
        g = f'android:type="linear" android:startX="{x1}" android:startY="{y1}" android:endX="{x2}" android:endY="{y2}"'
    else:
        _, cx, cy, r, stops = fill
        g = f'android:type="radial" android:centerX="{cx}" android:centerY="{cy}" android:gradientRadius="{r}"'
    items = "\n".join(f'                <item android:offset="{o}" android:color="{c}" />' for o, c in stops)
    return "", f'''
        <aapt:attr name="android:fillColor">
            <gradient {g}>
{items}
            </gradient>
        </aapt:attr>
    '''


def vector(layers, comment):
    body = []
    for kind, segs, fill in layers:
        d = "M0,0h108v108h-108z" if kind == "rect" else path_data(segs)
        attr, inner = vec_fill(fill)
        body.append(f'    <path android:pathData="{d}"{attr}>{inner}</path>' if inner else f'    <path android:pathData="{d}"{attr} />')
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- {comment} Generated by tools/make_icon.py; edit that, not this file. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
''' + "\n".join(body) + "\n</vector>\n"


def svg(layers):
    defs, body = [], []
    for i, (kind, segs, fill) in enumerate(layers):
        d = "M0,0h108v108h-108z" if kind == "rect" else path_data(segs).replace(",", " ")
        if isinstance(fill, str):
            f = fill
        else:
            stops = "".join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in fill[-1])
            if fill[0] == "linear":
                _, x1, y1, x2, y2, _ = fill
                defs.append(f'<linearGradient id="g{i}" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" gradientUnits="userSpaceOnUse">{stops}</linearGradient>')
            else:
                _, cx, cy, r, _ = fill
                defs.append(f'<radialGradient id="g{i}" cx="{cx}" cy="{cy}" r="{r}" gradientUnits="userSpaceOnUse">{stops}</radialGradient>')
            f = f"url(#g{i})"
        body.append(f'  <path fill="{f}" d="{d}"/>')
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="512" height="512">\n'
            '  <!-- FreeRaven icon master. Generated by tools/make_icon.py. -->\n'
            f'  <defs>{"".join(defs)}</defs>\n' + "\n".join(body) + "\n</svg>\n")


# ---------------------------------------------------------------- PNG rendering (Pillow only)
def flatten(segs, steps=28):
    polys, pts, cur = [], [], (0, 0)
    for s in segs:
        k = s[0]
        if k == "M":
            if pts:
                polys.append(pts)
            pts, cur = [(s[1], s[2])], (s[1], s[2])
        elif k == "L":
            cur = (s[1], s[2])
            pts.append(cur)
        elif k == "Q":
            (x0, y0), (cx, cy), (x, y) = cur, s[1:3], s[3:5]
            for i in range(1, steps + 1):
                t = i / steps
                u = 1 - t
                pts.append((u * u * x0 + 2 * u * t * cx + t * t * x, u * u * y0 + 2 * u * t * cy + t * t * y))
            cur = (x, y)
        elif k == "C":
            (x0, y0), (ax, ay), (bx, by), (x, y) = cur, s[1:3], s[3:5], s[5:7]
            for i in range(1, steps + 1):
                t = i / steps
                u = 1 - t
                pts.append((u ** 3 * x0 + 3 * u * u * t * ax + 3 * u * t * t * bx + t ** 3 * x,
                            u ** 3 * y0 + 3 * u * u * t * ay + 3 * u * t * t * by + t ** 3 * y))
            cur = (x, y)
    if pts:
        polys.append(pts)
    return polys


def rgb(h):
    h = h.lstrip("#")[-6:]
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def lerp_stops(stops, t):
    t = max(0.0, min(1.0, t))
    for (o0, c0), (o1, c1) in zip(stops, stops[1:]):
        if t <= o1:
            u = 0 if o1 == o0 else (t - o0) / (o1 - o0)
            a, b = rgb(c0), rgb(c1)
            return tuple(round(p + (q - p) * u) for p, q in zip(a, b))
    return rgb(stops[-1][1])


def fill_image(fill, size):
    if isinstance(fill, str):
        return Image.new("RGB", (size, size), rgb(fill))
    n = 216  # gradients are smooth: compute small, scale up
    img = Image.new("RGB", (n, n))
    px = img.load()
    for y in range(n):
        for x in range(n):
            u, v = (x + 0.5) * 108 / n, (y + 0.5) * 108 / n
            if fill[0] == "linear":
                _, x1, y1, x2, y2, stops = fill
                dx, dy = x2 - x1, y2 - y1
                t = ((u - x1) * dx + (v - y1) * dy) / (dx * dx + dy * dy)
            else:
                _, cx, cy, r, stops = fill
                t = math.hypot(u - cx, v - cy) / r
            px[x, y] = lerp_stops(stops, t)
    return img.resize((size, size), Image.BILINEAR)


def render(layers, size):
    S = size * 2
    f = S / 108
    img = Image.new("RGB", (S, S), (0, 0, 0))
    for kind, segs, fill in layers:
        mask = Image.new("L", (S, S), 255 if kind == "rect" else 0)
        if kind != "rect":
            d = ImageDraw.Draw(mask)
            for poly in flatten(segs):
                d.polygon([(x * f, y * f) for x, y in poly], fill=255)
        img = Image.composite(fill_image(fill, S), img, mask)
    return img.resize((size, size), Image.LANCZOS)


def launcher_preview(img, shape="circle"):
    """What a launcher shows: the middle 72 of the 108 canvas, masked."""
    size = img.size[0]
    c = int(size * 18 / 108)
    img = img.crop((c, c, size - c, size - c)).resize((size, size), Image.LANCZOS)
    m = Image.new("L", (size * 4, size * 4), 0)
    d = ImageDraw.Draw(m)
    if shape == "circle":
        d.ellipse([0, 0, size * 4 - 1, size * 4 - 1], fill=255)
    else:
        d.rounded_rectangle([0, 0, size * 4 - 1, size * 4 - 1], radius=size * 4 * 0.28, fill=255)
    m = m.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), m)
    return out


def safe_zone(layers):
    worst = 0
    for kind, segs, _ in layers:
        if kind == "rect":
            continue
        for poly in flatten(segs):
            worst = max(worst, max(math.hypot(x - 54, y - 54) for x, y in poly))
    return worst


def sheet():
    tiles = []
    for name, v in VARIANTS.items():
        full = render(v["background"] + v["foreground"], 384)
        for shape in ("circle", "squircle"):
            tiles.append(launcher_preview(full, shape))
        # Small: roughly how it reads on the home screen.
        small = launcher_preview(full, "squircle")
        tiles.append(small.resize((96, 96), Image.LANCZOS).resize((384, 384), Image.NEAREST))
        print(f"{name}: furthest point {safe_zone(v['foreground']):.1f} (safe zone 33)")
    cols = 3
    rows = math.ceil(len(tiles) / cols)
    out = Image.new("RGBA", (cols * 400, rows * 400), (40, 40, 40, 255))
    for i, t in enumerate(tiles):
        out.paste(t, ((i % cols) * 400 + 8, (i // cols) * 400 + 8), t)
    os.makedirs(OUT, exist_ok=True)
    out.save(os.path.join(OUT, "variants.png"))


def main(chosen="moon"):
    v = VARIANTS[chosen]
    os.makedirs(OUT, exist_ok=True)
    mono = v["mono"] or [(k, s, "#FFFFFF") for k, s, f in v["foreground"] if k != "rect"]
    files = {
        os.path.join(RES, "ic_launcher_background.xml"): vector(v["background"], "Icon background."),
        os.path.join(RES, "ic_launcher_foreground.xml"): vector(v["foreground"], "FreeRaven mark."),
        os.path.join(RES, "ic_launcher_monochrome.xml"): vector(mono, "Themed-icon layer (Android tints it)."),
        os.path.join(OUT, "freeraven_icon.svg"): svg(v["background"] + v["foreground"]),
    }
    for p, text in files.items():
        with open(p, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(text)
    full = render(v["background"] + v["foreground"], 512)
    launcher_preview(full, "circle").save(os.path.join(OUT, "freeraven_icon_512.png"))
    full.save(os.path.join(OUT, "freeraven_icon_full_canvas.png"))
    # How the themed (monochrome) icon looks: Android tints the layer on a plain background.
    themed = render([("rect", None, "#1E2A28")] + [(k, segs, "#BFEFE6") for k, segs, _ in mono], 256)
    launcher_preview(themed, "circle").save(os.path.join(OUT, "freeraven_icon_themed.png"))
    worst = safe_zone(v["foreground"])
    print(f"wrote '{chosen}', furthest point {worst:.1f} from centre (safe zone 33)")
    if worst > 33.5:
        sys.exit("outside the safe zone")


if __name__ == "__main__":
    if "--sheet" in sys.argv:
        sheet()
    else:
        main(next((a for a in sys.argv[1:] if a in VARIANTS), "moon"))
