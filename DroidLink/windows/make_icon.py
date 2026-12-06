"""Draws DroidLink.ico: a monitor and a phone joined by an arrow on a rounded, gradient tile.

Run: python make_icon.py  (needs Pillow). The .ico is committed, so the build does not need Python.
"""
from pathlib import Path

from PIL import Image, ImageDraw

S = 1024  # drawn large, scaled down for every icon size


def lerp(a, b, t):
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b))


def tile():
    top, bottom = (47, 183, 160), (28, 78, 158)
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


def main():
    img = tile()
    d = ImageDraw.Draw(img)
    white = (255, 255, 255, 255)
    blue = (28, 78, 158, 255)
    # monitor
    d.rounded_rectangle([150, 250, 700, 640], radius=40, fill=white)
    d.rectangle([185, 285, 665, 605], fill=blue)
    d.rectangle([380, 640, 470, 720], fill=white)
    d.rounded_rectangle([290, 710, 560, 760], radius=20, fill=white)
    # phone
    d.rounded_rectangle([720, 420, 880, 790], radius=36, fill=white)
    d.rectangle([742, 470, 858, 730], fill=blue)
    # arrow from phone to monitor
    d.polygon([(300, 445), (470, 445), (470, 385), (580, 470), (470, 555), (470, 495), (300, 495)], fill=white)
    sizes = [256, 128, 64, 48, 32, 24, 16]
    img.save(Path(__file__).with_name("DroidLink.ico"), sizes=[(s, s) for s in sizes])


if __name__ == "__main__":
    main()
