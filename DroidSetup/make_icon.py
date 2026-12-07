"""Draws DroidSetup.ico: a phone with an install arrow on a rounded, gradient tile.

Run: python make_icon.py  (needs Pillow). The .ico is committed, so the build does not need Python.
"""
from pathlib import Path

from PIL import Image, ImageDraw

S = 1024  # drawn large, scaled down for every icon size


def lerp(a, b, t):
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b))


def tile():
    # Diagonal gradient: deep blue-violet to Android green.
    top, bottom = (40, 44, 120), (22, 170, 120)
    grad = Image.new("RGBA", (S, S))
    px = grad.load()
    for y in range(S):
        for x in range(S):
            px[x, y] = lerp(top, bottom, (x + y) / (2 * S - 2)) + (255,)
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([24, 24, S - 24, S - 24], radius=210, fill=255)
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    out.paste(grad, (0, 0), mask)
    return out


def draw():
    img = tile()
    d = ImageDraw.Draw(img)
    white = (255, 255, 255, 255)
    shade = (0, 0, 0, 70)

    # Soft shadow of the phone.
    d.rounded_rectangle([318, 182, 726, 902], radius=88, fill=shade)
    # Phone body with screen.
    d.rounded_rectangle([300, 160, 708, 880], radius=88, fill=white)
    d.rounded_rectangle([344, 236, 664, 772], radius=30, fill=(30, 36, 90, 255))
    # Camera pill (a nod to DroidIsland) and home bar.
    d.rounded_rectangle([450, 190, 558, 214], radius=12, fill=(30, 36, 90, 255))
    d.rounded_rectangle([444, 818, 564, 838], radius=10, fill=(30, 36, 90, 255))

    # Install arrow on the screen.
    g = (60, 220, 150, 255)
    d.rounded_rectangle([474, 300, 534, 560], radius=22, fill=g)
    d.polygon([(384, 520), (624, 520), (504, 660)], fill=g)
    d.rounded_rectangle([404, 684, 604, 716], radius=16, fill=g)
    return img


def main():
    here = Path(__file__).resolve().parent
    big = draw()
    sizes = [256, 128, 64, 48, 32, 24, 16]
    big.resize((256, 256), Image.LANCZOS).save(here / "DroidSetup.ico", sizes=[(s, s) for s in sizes])
    big.resize((512, 512), Image.LANCZOS).save(here / "icon-preview.png")
    print("ok")


if __name__ == "__main__":
    main()
