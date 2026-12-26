#!/usr/bin/env python3
"""
Re-applies the Au Naturel palette shift to the machine textures.

The fork does not hand-repaint sprites; it moves the upstream palettes in HSV so the machines read
as Create-adjacent metal. That keeps the reskin reproducible: if upstream repaints a texture, rerun
this against the new file rather than re-deriving a hand edit.

Only coloured pixels move. Anything below GREY_THRESHOLD saturation is copied through untouched,
which is the whole reason this works: on the Bamboo Bee the bamboo yellows become brass while the
grey machinery underneath keeps its exact tone, and on the Tunnel Digger the safety orange becomes
brass panelling while the andesite-grey chassis is left alone. Without that guard the value
multiplier would lift the greys too, washing the chassis out.

Sources are read from the fork-point commit, never from the working tree. An HSV shift is not
idempotent -- applied twice it shifts twice -- so reading the file it is about to overwrite would
corrupt the texture a little more on every run. Reading the pristine upstream blob instead makes the
script safe to rerun, and makes it the single definition of the palette rather than a one-shot edit.

Requires ImageMagick and git on PATH. Run from anywhere:  python3 tools/retexture.py [--check]
"""
import argparse
import colorsys
import pathlib
import subprocess
import sys

ASSETS = pathlib.Path(__file__).resolve().parent.parent / "common/src/main/resources/assets/immersive_machinery/textures"

# Pixels at or below this HSV saturation are treated as structural metal and passed through
# unchanged. Black outlines, the grey chassis and white highlights all fall under it.
GREY_THRESHOLD = 0.12

# Fork point. Textures are read from here, not from disk, so the transform stays idempotent.
BASELINE = "0e66eb1"

REPO = pathlib.Path(__file__).resolve().parent.parent

# name -> (hue shift in degrees, saturation multiplier, value multiplier)
#
# Derived by taking the dominant colour of each texture and the Create material it should read as:
#   bamboo_bee    #C4B055 (bamboo, H49 S0.57 V0.77) -> brass       #D9A441 (H39 S0.70 V0.85)
#   tunnel_digger #BB6D18 (safety orange, H31 S0.87 V0.73) -> brass #C8A44D (H42 S0.62 V0.78)
#   copperfin     #E3826C (salmon, H11 S0.52 V0.89) -> copper      #C16D4B (H17 S0.61 V0.76)
# bamboo_bee is deliberately absent: its textures have since been repainted by hand, and rerunning
# a hue shift over the new art would corrupt it. Never re-add an entry for a hand-painted texture.
TRANSFORMS = {
    "tunnel_digger": (+11.0, 0.71, 1.07),
    "copperfin":     (+6.0, 1.17, 0.85),
}

# Item icons get the same treatment as the entity they depict, so the two stay in step.
# Textures repainted by hand. Listed so that re-adding one to TRANSFORMS by accident cannot
# silently overwrite the artwork.
HAND_PAINTED = {
    "entity/bamboo_bee.png",
    "item/bamboo_bee.png",
}

TARGETS = {
    "tunnel_digger": ["entity/tunnel_digger.png", "item/tunnel_digger.png"],
    "copperfin":     ["entity/copperfin.png", "item/copperfin.png"],
}


def shift(rgb, hue_deg, sat_mul, val_mul):
    r, g, b = (c / 255.0 for c in rgb)
    h, s, v = colorsys.rgb_to_hsv(r, g, b)
    if s <= GREY_THRESHOLD:
        return rgb
    h = (h + hue_deg / 360.0) % 1.0
    s = min(1.0, s * sat_mul)
    v = min(1.0, v * val_mul)
    r, g, b = colorsys.hsv_to_rgb(h, s, v)
    return tuple(int(round(c * 255)) for c in (r, g, b))


def baseline_blob(path):
    """The texture as it was at the fork point, as raw PNG bytes."""
    rel = path.relative_to(REPO).as_posix()
    return subprocess.run(["git", "-C", str(REPO), "show", f"{BASELINE}:{rel}"],
                          capture_output=True, check=True).stdout


def read_pixels(path):
    out = subprocess.run(["magick", "png:-", "-depth", "8", "txt:-"],
                         input=baseline_blob(path), capture_output=True, check=True).stdout.decode()
    header, *rows = out.splitlines()
    size = header.split(":")[1].split(",")
    width, height = int(size[0]), int(size[1])
    pixels = []
    for row in rows:
        # "x,y: (r,g,b,a)  #RRGGBBAA  name"
        hexcode = row.split("#")[1].split()[0]
        pixels.append(tuple(int(hexcode[i:i + 2], 16) for i in (0, 2, 4, 6)))
    return width, height, pixels


def write_pixels(path, width, height, pixels):
    lines = [f"# ImageMagick pixel enumeration: {width},{height},255,srgba"]
    for i, (r, g, b, a) in enumerate(pixels):
        lines.append(f"{i % width},{i // width}: ({r},{g},{b},{a})  #{r:02X}{g:02X}{b:02X}{a:02X}")
    # -strip and the excluded chunks keep the output byte-stable. Without them ImageMagick stamps
    # each write with the current time, so a rerun produced an identical image with a different file
    # and every run showed up as a spurious diff.
    subprocess.run(["magick", "txt:-", "-depth", "8", "-strip",
                    "-define", "png:exclude-chunk=date,time,tEXt,zTXt,iTXt",
                    f"png32:{path}"],
                   input="\n".join(lines), text=True, check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true",
                        help="report what would change without writing")
    args = parser.parse_args()

    for name, transform in TRANSFORMS.items():
        for rel in TARGETS[name]:
            path = ASSETS / rel
            if not path.exists():
                print(f"missing: {rel}", file=sys.stderr)
                continue
            if rel in HAND_PAINTED:
                print(f"{rel:32} skipped - hand painted")
                continue
            width, height, pixels = read_pixels(path)
            shifted = []
            changed = 0
            for r, g, b, a in pixels:
                if a == 0:
                    shifted.append((r, g, b, a))
                    continue
                nr, ng, nb = shift((r, g, b), *transform)
                if (nr, ng, nb) != (r, g, b):
                    changed += 1
                shifted.append((nr, ng, nb, a))
            print(f"{rel:32} {width}x{height}  {changed}/{len(pixels)} px shifted")
            if not args.check:
                write_pixels(path, width, height, shifted)


if __name__ == "__main__":
    main()
