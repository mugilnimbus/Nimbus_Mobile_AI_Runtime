# /// script
# requires-python = ">=3.11"
# dependencies = ["pillow>=10"]
# ///
"""Builds the Nimbus AI launcher icon from branding/nimbus-logo.webp.

Run from the repository root:  uv run branding/make_icons.py
The icon uses only the planet, without the NIMBUS text. The same planet, cut tight,
is the in-app logo (drawable-nodpi/nimbus_planet.png) for the header, Chat and the Allow dialog.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "branding" / "nimbus-logo.webp"
RES = ROOT / "ai-runtime" / "src" / "main" / "res"
# Adaptive icon foreground sizes: 108 dp at each density.
DENSITIES = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
IN_APP = 256  # px; sharp up to 64 dp on the densest phones
PLANET = 54 / 108  # a clean disc with clear space around it, no glow
TEXT_TOP = 1000  # the NIMBUS text starts below this row in the source image


def planet_disc(image: Image.Image) -> Image.Image:
    """Cuts the planet out of the transparent logo and returns it as a round RGBA image."""
    logo = image.convert("RGBA")
    solid = logo.getchannel("A").crop((0, 0, logo.width, TEXT_TOP)).point(lambda v: 255 if v > 200 else 0)
    disc = logo.crop(solid.getbbox())
    size = min(disc.size)
    disc = disc.resize((size, size), Image.LANCZOS)
    # A circle just inside the rim gives a crisp edge and drops the outer flare.
    mask = Image.new("L", (size, size), 0)
    inset = size * 0.012
    ImageDraw.Draw(mask).ellipse((inset, inset, size - inset, size - inset), fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(size * 0.002))
    disc.putalpha(mask)
    return disc


def foreground(disc: Image.Image, px: int) -> Image.Image:
    canvas = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    d = int(px * PLANET)
    canvas.alpha_composite(disc.resize((d, d), Image.LANCZOS), ((px - d) // 2, (px - d) // 2))
    return canvas


def main() -> None:
    disc = planet_disc(Image.open(SOURCE))
    for density, px in DENSITIES.items():
        folder = RES / f"mipmap-{density}"
        folder.mkdir(exist_ok=True)
        foreground(disc, px).save(folder / "ic_launcher_foreground.png", optimize=True)
    nodpi = RES / "drawable-nodpi"
    nodpi.mkdir(exist_ok=True)
    disc.resize((IN_APP, IN_APP), Image.LANCZOS).save(nodpi / "nimbus_planet.png", optimize=True)
    preview = Image.new("RGBA", (512, 512), (5, 7, 15, 255))
    preview.alpha_composite(foreground(disc, 512))
    preview.save(ROOT / "branding" / "nimbus-icon-512.png", optimize=True)


if __name__ == "__main__":
    main()
