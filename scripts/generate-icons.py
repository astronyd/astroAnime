#!/usr/bin/env python3
"""Generate original astroAnime icons and Android TV banner cleanly via Pillow."""
import math
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def draw_astro_icon(size: int) -> Image.Image:
    scale = 4  # 4x supersampling for razor-sharp anti-aliasing
    s = size * scale
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    px = img.load()

    # Rounded obsidian background with subtle violet/indigo radial glow
    radius = int(s * 0.22)
    cx_glow, cy_glow = s * 0.34, s * 0.28
    max_d = s * 0.85

    mask = Image.new("L", (s, s), 0)
    mdraw = ImageDraw.Draw(mask)
    mdraw.rounded_rectangle([0, 0, s - 1, s - 1], radius=radius, fill=255)
    mpx = mask.load()

    for y in range(s):
        for x in range(s):
            if mpx[x, y] == 0:
                continue
            d = math.hypot(x - cx_glow, y - cy_glow) / max_d
            t = min(1.0, max(0.0, d))
            r = int(30 * (1 - t) + 8 * t)
            g = int(26 * (1 - t) + 9 * t)
            b = int(58 * (1 - t) + 16 * t)
            px[x, y] = (r, g, b, mpx[x, y])

    draw = ImageDraw.Draw(img)

    # Subtle outer violet rim
    bw = max(2, int(s * 0.012))
    draw.rounded_rectangle(
        [bw * 2, bw * 2, s - 1 - bw * 2, s - 1 - bw * 2],
        radius=max(4, radius - bw * 2),
        outline=(124, 92, 255, 85),
        width=bw,
    )

    # Rotated orbital ellipse drawn on separate layer for clean rotation
    orbit_layer = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    odraw = ImageDraw.Draw(orbit_layer)
    ow = max(3, int(s * 0.032))
    odraw.ellipse(
        [s * 0.14, s * 0.36, s * 0.86, s * 0.64],
        outline=(99, 128, 255, 235),
        width=ow,
    )
    orbit_layer = orbit_layer.rotate(26, resample=Image.Resampling.BICUBIC)
    img.alpha_composite(orbit_layer)

    # Central play-star triangle with subtle violet-blue luminous gradient feel
    tri = [
        (s * 0.41, s * 0.30),
        (s * 0.70, s * 0.50),
        (s * 0.41, s * 0.70),
    ]
    # Dark separation outline
    draw.polygon(tri, fill=(238, 242, 255, 255), outline=(124, 92, 255, 220))
    # Inner accent facet
    inner_tri = [
        (s * 0.44, s * 0.36),
        (s * 0.63, s * 0.50),
        (s * 0.44, s * 0.64),
    ]
    draw.polygon(inner_tri, fill=(196, 181, 253, 120))

    # 4-point electric-blue star sparkle top-right
    sx, sy = s * 0.72, s * 0.28
    sr, sr_in = s * 0.072, s * 0.022
    star_pts = [
        (sx, sy - sr),
        (sx + sr_in, sy - sr_in),
        (sx + sr, sy),
        (sx + sr_in, sy + sr_in),
        (sx, sy + sr),
        (sx - sr_in, sy + sr_in),
        (sx - sr, sy),
        (sx - sr_in, sy - sr_in),
    ]
    draw.polygon(star_pts, fill=(56, 189, 248, 255))

    # Orbiting moon dot bottom-left
    mx, my, mr = s * 0.28, s * 0.69, s * 0.025
    draw.ellipse([mx - mr, my - mr, mx + mr, my + mr], fill=(167, 139, 250, 255))

    return img.resize((size, size), Image.Resampling.LANCZOS)


def draw_tv_banner(width: int = 320, height: int = 180) -> Image.Image:
    s = 4  # 4x supersampling for crisp TV typography & emblem
    w, h = width * s, height * s
    img = Image.new("RGBA", (w, h), (8, 9, 16, 255))
    px = img.load()
    cx, cy = w * 0.34, h * 0.48
    max_d = w * 0.72
    for y in range(h):
        for x in range(w):
            t = x / w
            d = math.hypot(x - cx, y - cy) / max_d
            glow = max(0.0, 1.0 - d)
            r = int(8 + 26 * (glow ** 1.35) + 6 * t)
            g = int(9 + 18 * (glow ** 1.35) + 8 * t)
            b = int(16 + 52 * (glow ** 1.25) + 20 * t)
            px[x, y] = (min(255, r), min(255, g), min(255, b), 255)

    draw = ImageDraw.Draw(img)

    # Crisp large astroAnime orbital play icon on left-center (scaled identically from mobile icon)
    icon_sz = int(height * 0.44) * s
    icon = draw_astro_icon(icon_sz)

    word_size = int(height * 0.165) * s
    font_candidates = [
        "/usr/share/fonts/rsms-inter-fonts/InterDisplay-Bold.ttf",
        "/usr/share/fonts/rsms-inter-fonts/Inter-Bold.ttf",
        "/usr/share/fonts/rsms-inter-fonts/Inter-SemiBold.ttf",
        "/usr/share/fonts/gnu-free/FreeSansBold.ttf",
        "/usr/share/fonts/google-noto-sans-fonts/NotoSans-Bold.ttf",
    ]
    font_word = None
    for fp in font_candidates:
        if os.path.exists(fp):
            font_word = ImageFont.truetype(fp, word_size)
            break
    if font_word is None:
        font_word = ImageFont.load_default(size=word_size)

    word = "astroAnime"
    tb = draw.textbbox((0, 0), word, font=font_word)
    word_w = tb[2] - tb[0]
    word_h = tb[3] - tb[1]
    gap = int(width * 0.045) * s
    total_w = icon_sz + gap + word_w
    start_x = (w - total_w) // 2

    img.alpha_composite(icon, (start_x, (h - icon_sz) // 2))
    text_x = start_x + icon_sz + gap
    text_y = (h - word_h) // 2 - tb[1] - int(height * 0.03) * s
    draw.text((text_x, text_y), word, fill=(248, 250, 252, 255), font=font_word)

    # Clean luminous accent underline spanning under wordmark (no micro text or fake bars)
    line_y = text_y + word_h + tb[1] + int(height * 0.055) * s
    draw.rounded_rectangle(
        [text_x, line_y, text_x + int(word_w * 0.48), line_y + max(3, int(height * 0.024) * s)],
        radius=max(2, int(2 * s)),
        fill=(56, 189, 248, 230),
    )

    return img.resize((width, height), Image.Resampling.LANCZOS)


def generate_tv_banners_only():
    for dens, (bw, bh) in [
        ("mdpi", (160, 90)),
        ("hdpi", (240, 135)),
        ("xhdpi", (320, 180)),
        ("xxhdpi", (480, 270)),
        ("xxxhdpi", (640, 360)),
    ]:
        out_dir = os.path.join(ROOT, "android", "tv", "src", "main", "res", f"drawable-{dens}")
        os.makedirs(out_dir, exist_ok=True)
        draw_tv_banner(bw, bh).save(os.path.join(out_dir, "tv_banner.png"))
    print("Generated Android TV banners (mdpi..xxxhdpi) cleanly.")


def main():
    import sys
    if "--android-tv-banner" in sys.argv:
        generate_tv_banners_only()
        return

    tauri_icons = os.path.join(ROOT, "desktop", "src-tauri", "icons")
    os.makedirs(tauri_icons, exist_ok=True)

    for sz, name in [(32, "32x32.png"), (128, "128x128.png"), (256, "128x128@2x.png"), (512, "icon.png")]:
        draw_astro_icon(sz).save(os.path.join(tauri_icons, name))

    # Multi-size ICO for Windows readiness
    icon_256 = draw_astro_icon(256)
    icon_256.save(os.path.join(tauri_icons, "icon.ico"), sizes=[(16, 16), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])

    # Desktop public icon
    draw_astro_icon(192).save(os.path.join(ROOT, "desktop", "public", "astroanime-icon.png"))

    # Android Mobile & TV mipmap launcher icons
    densities = [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]
    for module in ("mobile", "tv"):
        for dens, sz in densities:
            out_dir = os.path.join(ROOT, "android", module, "src", "main", "res", f"mipmap-{dens}")
            os.makedirs(out_dir, exist_ok=True)
            im = draw_astro_icon(sz)
            im.save(os.path.join(out_dir, "ic_launcher.png"))
            im.save(os.path.join(out_dir, "ic_launcher_round.png"))

    # Android TV banner (drawable-xhdpi 320x180)
    tv_drawable = os.path.join(ROOT, "android", "tv", "src", "main", "res", "drawable-xhdpi")
    os.makedirs(tv_drawable, exist_ok=True)
    draw_tv_banner(320, 180).save(os.path.join(tv_drawable, "tv_banner.png"))

    print("Generated all astroAnime icons and TV banner successfully.")


if __name__ == "__main__":
    main()
