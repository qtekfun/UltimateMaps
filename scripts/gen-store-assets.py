#!/usr/bin/env python3
"""Draws the store icon (512 px) and the feature graphic (1024x500) from the adaptive launcher icon.

Shapes and colours are read from app/src/main/res/drawable/ic_launcher_foreground.xml and ic_launcher_background.xml
(108 dp viewport, absolute M L H V Q C Z path commands). Output goes to fastlane/metadata/android/en-US/images/.
Needs Pillow. Usage: scripts/gen-store-assets.py [output_dir]
"""
import os
import re
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
SS = 4  # supersampling
INK, SOFT = (0x2B, 0x2A, 0x22), (0x4A, 0x46, 0x36)


def shapes(name):
    """The (colour, path data) of every path of a vector drawable, back to front."""
    with open(os.path.join(RES, name), encoding="utf-8") as f:
        paths = re.findall(r"<path(.*?)/>", f.read(), re.S)
    return [("#" + re.search(r'fillColor="#FF([0-9A-F]{6})"', p).group(1), re.search(r'pathData="([^"]+)"', p).group(1))
            for p in paths]


def outlines(data, n=24):
    """The closed outlines of a path as lists of points, with its curves flattened."""
    out = []
    for cmd, args in re.findall(r"([MLHVQCZ])([^MLHVQCZ]*)", data):
        v = [float(x) for x in re.findall(r"-?[\d.]+", args)]
        if cmd == "M":
            out.append([tuple(v)])
        elif cmd == "H":
            out[-1].append((v[0], out[-1][-1][1]))
        elif cmd == "V":
            out[-1].append((out[-1][-1][0], v[0]))
        elif cmd == "L":
            out[-1] += list(zip(v[::2], v[1::2]))
        elif cmd in "QC":
            step = 4 if cmd == "Q" else 6
            for i in range(0, len(v), step):
                pts = [out[-1][-1], *zip(v[i:i + step:2], v[i + 1:i + step:2])]
                for k in range(1, n + 1):
                    q, t = pts, k / n
                    while len(q) > 1:  # de Casteljau
                        q = [((1 - t) * a[0] + t * b[0], (1 - t) * a[1] + t * b[1]) for a, b in zip(q, q[1:])]
                    out[-1].append(q[0])
    return out


def draw(img, scale, dx, dy):
    """Draws the foreground on img: a point p of the viewport lands on p * scale + (dx, dy)."""
    for colour, data in shapes("ic_launcher_foreground.xml"):
        mask = Image.new("1", img.size, 0)
        for points in outlines(data):  # even-odd fill
            one = Image.new("1", img.size, 0)
            ImageDraw.Draw(one).polygon([(x * scale + dx, y * scale + dy) for x, y in points], fill=1)
            mask = ImageChops.logical_xor(mask, one)
        img.paste(colour, (0, 0), mask)


def background():
    return shapes("ic_launcher_background.xml")[0][0]


def icon(size):
    """The 72 dp that a launcher mask shows, edge to edge: the stores round it themselves."""
    big = size * SS
    img = Image.new("RGB", (big, big), background())
    draw(img, big / 72, -18 * big / 72, -18 * big / 72)
    return img.resize((size, size), Image.LANCZOS)


def feature(w=1024, h=500):
    img = Image.new("RGB", (w * SS, h * SS), background())
    draw(img, 5 * SS, -47 * SS, -20 * SS)
    img = img.resize((w, h), Image.LANCZOS)
    d = ImageDraw.Draw(img)

    def font(size, weight):
        for f in ("/usr/share/fonts/google-noto-vf/NotoSans[wght].ttf", "/usr/share/fonts/open-sans/OpenSans-Bold.ttf",
                  "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-Bold.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"):
            if os.path.exists(f):
                face = ImageFont.truetype(f, size)
                if "[wght]" in f:
                    face.set_variation_by_axes([weight])
                return face
        return ImageFont.load_default()
    d.text((382, 152), "UltimateMaps", font=font(78, 700), fill=INK)
    d.text((386, 266), "Offline maps and navigation.", font=font(34, 500), fill=SOFT)
    d.text((386, 316), "Private. No tracking. Open source.", font=font(34, 500), fill=SOFT)
    return img


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "fastlane", "metadata", "android", "en-US", "images")
    os.makedirs(out, exist_ok=True)
    icon(512).save(os.path.join(out, "icon.png"), optimize=True)
    feature().save(os.path.join(out, "featureGraphic.png"), optimize=True)
    print("written to", os.path.abspath(out))


if __name__ == "__main__":
    main()
