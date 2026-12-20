#!/usr/bin/env python3
"""Generate the legacy (pre-API-26) launcher icon PNGs from the adaptive
icon sources.

The app ships only mipmap-anydpi-v26 adaptive icons; Android 7.0 (API
24/25) cannot load them and the launcher falls back to the default
system icon. This script derives mipmap-<density>/ic_launcher.png and
ic_launcher_round.png from the very sources the adaptive icon uses:

- the adaptive icon XML (background/foreground drawable references),
- the background color from values/colors.xml,
- the foreground vector drawable, rendered with Android's fill
  semantics (an open subpath is implicitly closed at fill time — a
  straight-line polyline therefore paints no area, exactly as the
  framework renders it),

so the PNGs show the same composition a masked launcher shows: the
central 72x72 of the 108x108 viewport scaled into the launcher icon,
never a zoomed crop. The round variant is the same render clipped to
the inscribed circle. Densities: mdpi 48, hdpi 72, xhdpi 96,
xxhdpi 144, xxxhdpi 192.

Regenerate with a rasterizer on PATH (kept out of the repo on purpose):

    nix-shell -p librsvg --run 'python3 scripts/gen-legacy-icons.py'

Anything other than a color background or a vector foreground fails
loudly rather than guessing.
"""

import re
import subprocess
import sys
import tempfile
from pathlib import Path

RES = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res"
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# A launcher mask shows the central 72x72 of the 108x108 adaptive canvas.
VISIBLE = (18.0, 18.0, 72.0, 72.0)  # x, y, w, h


def die(msg):
    sys.exit(f"gen-legacy-icons: {msg}")


def read(path: Path) -> str:
    return path.read_text()


def resolve_color(ref: str) -> str:
    """@color/name -> #RRGGBB from values/colors.xml. Android colors are
    #AARRGGBB; a non-opaque icon background is not a thing, so the alpha
    byte must be FF."""
    m = re.fullmatch(r"@color/(\w+)", ref)
    if not m:
        die(f"unsupported background reference {ref!r} (only @color/ is supported)")
    name = m.group(1)
    colors = read(RES / "values" / "colors.xml")
    m = re.search(rf'<color name="{name}">(#[0-9A-Fa-f]+)</color>', colors)
    if not m:
        die(f"color {name!r} not found in values/colors.xml")
    return normalize_color(m.group(1))


def normalize_color(argb: str) -> str:
    """Android #AARRGGBB / #RRGGBB -> SVG-safe #RRGGBB."""
    hexpart = argb[1:]
    if len(hexpart) == 6:
        return "#" + hexpart.upper()
    if len(hexpart) == 8:
        if hexpart[:2].upper() != "FF":
            die(f"{argb} is not fully opaque; refusing to bake transparency into the icon")
        return "#" + hexpart[2:].upper()
    die(f"unsupported color literal {argb!r}")


def parse_adaptive(path: Path):
    text = read(path)
    bg = re.search(r'<background android:drawable="([^"]+)"', text)
    fg = re.search(r'<foreground android:drawable="([^"]+)"', text)
    if not bg or not fg:
        die(f"{path} is missing a background/foreground layer")
    return bg.group(1), fg.group(1)


def parse_vector(path: Path):
    """Vector drawable -> (viewport, [svg path elements])."""
    text = read(path)
    vw = re.search(r'android:viewportWidth="([\d.]+)"', text)
    vh = re.search(r'android:viewportHeight="([\d.]+)"', text)
    if not vw or not vh:
        die(f"{path} is missing viewportWidth/viewportHeight")
    viewport = (float(vw.group(1)), float(vh.group(1)))
    paths = []
    for pm in re.finditer(r"<path\b([^>]*)/?>", text):
        attrs = pm.group(1)
        d = re.search(r'android:pathData="([^"]+)"', attrs)
        if not d:
            continue
        fill = re.search(r'android:fillColor="([^"]+)"', attrs)
        fill_color = fill.group(1) if fill else None
        if fill_color and fill_color.startswith("#"):
            fill_color = normalize_color(fill_color)
        elif fill_color and fill_color.startswith("@"):
            fill_color = resolve_color(fill_color)
        elem = {"d": d.group(1), "fill": fill_color, "stroke": None}
        stroke = re.search(r'android:strokeColor="([^"]+)"', attrs)
        if stroke:
            elem["stroke"] = stroke.group(1)
        paths.append(elem)
    if not paths:
        die(f"{path} has no path data")
    return viewport, paths


def svg_document(size: int, viewport, bg_color, paths, round_mask: bool) -> str:
    full_w, full_h = viewport
    # Launcher masks show the central 72x72 of the canvas; crop to exactly that.
    vx = (full_w - VISIBLE[2]) / 2.0
    vy = (full_h - VISIBLE[3]) / 2.0
    vw, vh = VISIBLE[2], VISIBLE[3]
    cx, cy = full_w / 2.0, full_h / 2.0
    # The background layer covers the entire adaptive canvas, not just the window.
    body = [f'<rect x="0" y="0" width="{full_w:g}" height="{full_h:g}" fill="{bg_color}"/>']
    for p in paths:
        attrs = f'd="{p["d"]}"'
        attrs += f' fill="{p["fill"]}"' if p["fill"] else ' fill="none"'
        if p["stroke"]:
            attrs += f' stroke="{p["stroke"]}"'
        body.append(f'<path {attrs}/>')
    content = "".join(body)
    clip = ""
    if round_mask:
        clip = f'<clipPath id="round"><circle cx="{cx:g}" cy="{cy:g}" r="{vw / 2.0:g}"/></clipPath>'
        content = f'<g clip-path="url(#round)">{content}</g>'
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vx:g} {vy:g} {vw:g} {vh:g}" '
        f'width="{size}" height="{size}">{clip}{content}</svg>'
    )


def rasterize(svg: str, size: int, out: Path):
    with tempfile.NamedTemporaryFile("w", suffix=".svg", delete=False) as f:
        f.write(svg)
        svg_path = Path(f.name)
    try:
        subprocess.run(
            ["rsvg-convert", "-w", str(size), "-h", str(size), "-o", str(out), str(svg_path)],
            check=True,
        )
    except FileNotFoundError:
        die("rsvg-convert not found — run under: nix-shell -p librsvg")
    finally:
        svg_path.unlink(missing_ok=True)


def main():
    rsvg = subprocess.run(["sh", "-c", "command -v rsvg-convert"], capture_output=True)
    if rsvg.returncode != 0:
        die("rsvg-convert not on PATH — run under: nix-shell -p librsvg")

    bg_ref, fg_ref = parse_adaptive(RES / "mipmap-anydpi-v26" / "ic_launcher.xml")
    bg_color = resolve_color(bg_ref)
    if fg_ref.startswith("@"):
        fg_path = RES / (fg_ref.replace("@drawable/", "drawable/") + ".xml")
    else:
        die(f"unsupported foreground reference {fg_ref!r}")
    viewport, paths = parse_vector(fg_path)

    for name, round_mask in (("ic_launcher", False), ("ic_launcher_round", True)):
        for density, size in DENSITIES.items():
            out_dir = RES / f"mipmap-{density}"
            out_dir.mkdir(parents=True, exist_ok=True)
            out = out_dir / f"{name}.png"
            rasterize(svg_document(size, viewport, bg_color, paths, round_mask), size, out)
            print(f"{out.relative_to(RES.parent.parent)}  {size}x{size}")


if __name__ == "__main__":
    main()
