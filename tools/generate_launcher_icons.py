#!/usr/bin/env python3
"""Generate WristGit launcher icon PNGs from the vector artwork.

Source of truth: src/main/res/drawable/ic_watch.xml (Android vector drawable).
Outputs:
  src/main/res/mipmap-<density>/ic_launcher.png
  src/main/res/mipmap-<density>/ic_launcher_round.png

Requires: pip install cairosvg
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import cairosvg

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "src/main/res/drawable/ic_watch.xml"
RES = ROOT / "src/main/res"

NS = "{http://schemas.android.com/apk/res/android}"
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}

# Center and radius of the smallest circle enclosing the whole artwork,
# measured in the 100x100 viewport of ic_watch.xml. The artwork is scaled
# around this point so every launcher mask (circle or rounded square) keeps
# the GitHub cat and the green watch fully visible.
CX, CY = 53.381, 54.174

SANDBOX = 100.0
# Legacy square icon: centered with a ~3% margin on every side.
LEGACY_SCALE = 0.85
# Round icon: black full-bleed circle, artwork fitted with a ~10% margin.
ROUND_SCALE = 0.72


def load_paths():
    root = ET.parse(SRC).getroot()
    paths = []
    for p in root.findall("path"):
        a = p.attrib
        paths.append(
            {
                "d": re.sub(r"\s+", " ", a.get(NS + "pathData", "")).strip(),
                "fill": a.get(NS + "fillColor"),
                "stroke": a.get(NS + "strokeColor"),
                "sw": a.get(NS + "strokeWidth"),
                "cap": a.get(NS + "strokeLineCap"),
                "join": a.get(NS + "strokeLineJoin"),
            }
        )
    return paths


def path_svg(p):
    s = '<path d="%s" fill="%s"' % (p["d"], p["fill"] or "none")
    if p["stroke"]:
        s += ' stroke="%s" stroke-width="%s"' % (p["stroke"], p["sw"] or 1)
    else:
        s += ' stroke="none"'
    if p["cap"]:
        s += ' stroke-linecap="%s"' % p["cap"]
    if p["join"]:
        s += ' stroke-linejoin="%s"' % p["join"]
    return s + "/>"


def svg(inner):
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" '
        'viewBox="0 0 100 100">%s</svg>' % inner
    )


def main():
    if not SRC.is_file():
        sys.exit("missing source vector: %s" % SRC)
    inner = "\n".join(path_svg(p) for p in load_paths())

    tx = SANDBOX / 2 - LEGACY_SCALE * CX
    ty = SANDBOX / 2 - LEGACY_SCALE * CY
    legacy = svg(
        '<g transform="translate(%.3f,%.3f) scale(%s)">%s</g>'
        % (tx, ty, LEGACY_SCALE, inner)
    )

    rtx = SANDBOX / 2 - ROUND_SCALE * CX
    rty = SANDBOX / 2 - ROUND_SCALE * CY
    round_icon = svg(
        '<circle cx="50" cy="50" r="50" fill="#0D1117"/>'
        '<g transform="translate(%.3f,%.3f) scale(%s)">%s</g>'
        % (rtx, rty, ROUND_SCALE, inner)
    )

    for density, size in DENSITIES.items():
        out_dir = RES / ("mipmap-" + density)
        out_dir.mkdir(parents=True, exist_ok=True)
        cairosvg.svg2png(
            bytestring=legacy.encode(),
            write_to=str(out_dir / "ic_launcher.png"),
            output_width=size,
            output_height=size,
        )
        cairosvg.svg2png(
            bytestring=round_icon.encode(),
            write_to=str(out_dir / "ic_launcher_round.png"),
            output_width=size,
            output_height=size,
        )
        print("generated %s (%dx%d)" % (out_dir, size, size))


if __name__ == "__main__":
    main()
