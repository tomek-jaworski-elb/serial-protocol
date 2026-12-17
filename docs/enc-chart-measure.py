# /// script
# requires-python = ">=3.11"
# dependencies = ["numpy", "pillow", "scipy"]
# ///
"""Checks that an ENC chart lies where the map image and the previous ENC chart lie. See enc-chart-update.md.

  uv run docs/enc-chart-measure.py NEW.json [--old OLD.json] [--overlay OUT.png] [--jpg MAP.jpg]

NEW.json and OLD.json are answers of GET /enc-chart. Keep them and OUT.png outside the repository: they are chart data.
Exit code: 0 = every check passed, 1 = at least one STOP.
"""
import argparse
import json
import math
import pathlib
import sys
from collections import Counter

import numpy as np
from PIL import Image, ImageDraw
from scipy.ndimage import distance_transform_edt
from scipy.spatial import cKDTree

# getScaledPoints() in ship-geometry.js: lake metres (east, north) to pixels of the map image
PX, EAST, NORTH = 2.407, 64, 506
LIMIT_M = 2.0
REACH_PX = 24  # how far a shift is searched, 10 m
# Parts of the map image with quays and breakwaters, in pixels: x0, y0, x1, y1
REGIONS = {
    "port north": (140, 920, 330, 1100), "port centre": (170, 1030, 370, 1170), "west canal": (110, 1140, 190, 1380),
    "port east": (320, 1140, 490, 1370), "narrows": (400, 1350, 620, 1650), "south harbour": (520, 2200, 700, 2400),
    "LNG and oil terminal": (810, 2270, 1090, 2480), "islet": (480, 1980, 760, 2120), "Pilot's Canal": (930, 830, 1050, 1210),
}
# Centres of the symbols on the map image, in lake metres (east, north)
IMAGE_BEACONS = {"T1": (126.7, -178.6), "T-2": (347.8, -248.0), "T-3": (297.1, -399.7), "HR": (359.8, -378.9)}
# The two points that define the lake metres (EncChart.toLake)
DEFINING = {"SBM": (77.07, -97.25), "FPSO": (378.3, -191.8)}

stops = 0


def report(ok, text):
    global stops
    stops += not ok
    print("ok   " if ok else "STOP ", text)


def objects(chart, *classes):
    return [o for c in classes for o in chart.get(c, {}).get("objects", [])]


def positions(o):
    """Every part of a line or area as an array of (east, north)."""
    return [np.array(p).reshape(-1, 2) for p in o["parts"]]


def pixels(points):
    return [((e + EAST) * PX, (NORTH - n) * PX) for e, n in points]


def named_points(chart):
    found = {}
    for cls in chart:
        for o in objects(chart, cls):
            if o["type"] == "P" and o.get("name") and cls != "LIGHTS":
                found.setdefault((cls, o["name"]), []).append(tuple(o["parts"][0][:2]))
    return {k: v[0] for k, v in found.items() if len(v) == 1}


def quays(chart, size):
    image = Image.new("1", size)
    draw = ImageDraw.Draw(image)
    for o in objects(chart, "SLCONS"):
        if o["type"] != "P":
            for part in positions(o):
                draw.line(pixels(part), fill=1)
    return np.asarray(image)


def shift(lines, distance, box):
    """(metres east, metres north, rest in pixels) by which the lines in the box are off; None = no lines there."""
    x0, y0, x1, y1 = box
    ys, xs = np.nonzero(lines[y0:y1, x0:x1])
    if len(xs) < 40:
        return None
    steps = range(-REACH_PX, REACH_PX + 1)
    rest, _, dx, dy = min((np.minimum(distance[ys + y0 + dy, xs + x0 + dx], 6).mean(), abs(dx) + abs(dy), dx, dy)
                          for dy in steps for dx in steps)
    return -dx / PX, dy / PX, rest


def check_quays(title, lines, target):
    print(f"\n{title}: shift of the quays, limit {LIMIT_M} m")
    distance = distance_transform_edt(~target)
    for name, box in REGIONS.items():
        found = shift(lines, distance, box)
        if found is None:
            report(False, f"{name}: the chart has no quays here")
            continue
        east, north, rest = found
        metres = math.hypot(east, north)
        report(metres <= LIMIT_M and rest < 2.5, f"{name}: {metres:.1f} m (east {east:+.1f}, north {north:+.1f}), rest {rest:.1f} px")


def check_points(title, points, expected, limit):
    print(f"\n{title}, limit {limit} m")
    for name, (east, north) in expected.items():
        at = next((p for (_, n), p in points.items() if n == name), None)
        if at is None:
            report(False, f"{name}: not in the chart")
        else:
            metres = math.hypot(at[0] - east, at[1] - north)
            report(metres <= limit, f"{name}: {metres:.1f} m")


def shore(chart):
    points = []
    for o in objects(chart, "COALNE"):
        for part in positions(o):
            for a, b in zip(part, part[1:]):
                points += list(np.linspace(a, b, max(2, int(math.dist(a, b)))))
    return np.array(points)


def compare_charts(new, old):
    print("\nNew chart against the previous chart (read and judge; only the quays above can STOP)")
    count = lambda chart: Counter((c, o["type"]) for c in chart for o in objects(chart, c))
    a, b = count(old), count(new)
    for key in sorted(a.keys() | b.keys()):
        if a[key] != b[key]:
            print(f"     {'/'.join(key)}: {a[key]} -> {b[key]} objects")
    before, after = named_points(old), named_points(new)
    for key in sorted(before.keys() | after.keys()):
        if key not in after or key not in before:
            print(f"     {key[0]} {key[1]}: {'added' if key in after else 'gone'}")
        elif math.dist(before[key], after[key]) > 1:
            print(f"     {key[0]} {key[1]}: moved {math.dist(before[key], after[key]):.1f} m")
    if len(shore(new)) and len(shore(old)):
        off = cKDTree(shore(old)).query(shore(new))[0]
        print(f"     shoreline: median {np.median(off):.1f} m, largest {off.max():.1f} m")


def overlay(chart, image, out):
    margin = 120
    page = Image.new("RGB", (image.width + 2 * margin, image.height + 2 * margin), "white")
    page.paste(image, (margin, margin))
    draw = ImageDraw.Draw(page)
    for classes, colour in ((("COALNE",), "red"), (("SLCONS", "PONTON"), "magenta")):
        for o in objects(chart, *classes):
            if o["type"] != "P":
                for part in positions(o):
                    draw.line([(x + margin, y + margin) for x, y in pixels(part)], fill=colour, width=2)
    page.save(out)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    root = pathlib.Path(__file__).resolve().parent.parent
    args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    args.add_argument("new", type=pathlib.Path)
    args.add_argument("--old", type=pathlib.Path)
    args.add_argument("--overlay", type=pathlib.Path)
    args.add_argument("--jpg", type=pathlib.Path, default=root / "src/main/resources/static/img/MapaSilm_2666x4000.jpg")
    args = args.parse_args()

    new = json.loads(args.new.read_text(encoding="utf-8"))
    image = Image.open(args.jpg).convert("RGB")
    lines = quays(new, image.size)

    check_quays("New chart against the map image", lines, np.asarray(image).max(axis=2) < 120)
    check_points("Beacons against their symbols on the map image", named_points(new), IMAGE_BEACONS, 3.0)
    check_points("Defining points (zero by construction, proves nothing about the position)", named_points(new), DEFINING, 0.5)
    if args.old:
        old = json.loads(args.old.read_text(encoding="utf-8"))
        check_quays("New chart against the previous chart", lines, quays(old, image.size))
        compare_charts(new, old)
    if args.overlay:
        overlay(new, image, args.overlay)
    print(f"\n{stops} STOP" if stops else "\nAll checks passed.")
    return 1 if stops else 0


if __name__ == "__main__":
    sys.exit(main())
