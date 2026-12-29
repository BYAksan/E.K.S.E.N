"""F logosundan dönen GIF ve GitHub banner'ı üretir (yalnız Pillow gerekir)."""
import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).parent
FONT = OUT.parent.parent / "android-kiosk/app/src/main/res/font/jost.ttf"
CREAM, INK, RED = (236, 227, 208), (23, 21, 19), (216, 67, 43)
R, TILT = 305, math.radians(18)
LON = 8  # derece başına doku sütunu
E_SHAPE = [[(335, 250), (425, 285), (425, 715), (335, 750)],
           [(448, 285), (700, 320), (700, 392), (448, 377)],
           [(448, 458), (700, 464), (700, 536), (448, 542)],
           [(448, 623), (700, 608), (700, 680), (448, 715)]]


def texture():
    """Küre yüzeyi: yatay eksen boylam, dikey eksen logo koordinatındaki y."""
    w = 360 * LON
    tex = Image.new("P", (w, 1000), 1)                  # 1 = siyah yarım
    d = ImageDraw.Draw(tex)
    d.rectangle([w // 2, 0, w, 999], fill=2)            # 2 = kırmızı yarım
    plain = tex.tobytes()                              # E'siz: kürenin dış çeperi için
    for poly in E_SHAPE:
        pts = []
        for i, (x0, y0) in enumerate(poly):
            x1, y1 = poly[(i + 1) % len(poly)]
            for s in range(80):
                x, y = x0 + (x1 - x0) * s / 80, y0 + (y1 - y0) * s / 80
                half = math.sqrt(R * R - (y - 500) ** 2)
                lon = math.degrees(math.asin(max(-1, min(1, (x - 500) / half))))
                pts.append(((lon + 180) * LON, y))
        for turn in (-180, 0, 180):                     # E hem önde hem arkada; 0 = krem
            d.polygon([(u + turn * LON, v) for u, v in pts], fill=0)
    return tex.tobytes(), plain, w


def gif(size=540, work=1080, frames=72, ms=50):
    tex, plain, w = texture()
    k = 1000 / work
    c, s = math.cos(TILT), math.sin(TILT)
    pixels = []  # (hedef, doku satırı başı, sütun)
    for py in range(work):
        for px in range(work):
            dx, dy = (px + .5) * k - 500, (py + .5) * k - 500
            x, y = dx * c + dy * s, -dx * s + dy * c    # 18° eğimi geri al
            if x * x + y * y <= R * R:
                lon = math.degrees(math.asin(x / math.sqrt(R * R - y * y or 1e-9)))
                pixels.append((py * work + px, int(y + 500) * w, int((lon + 180) * LON), x * x + y * y > (R - 6) ** 2))

    base = Image.new("P", (work, work), 0)
    axis = [(x - 500, y - 500) for x, y in [(371, 150), (389, 150), (389, 850), (371, 850)]]
    ImageDraw.Draw(base).polygon([((x * c - y * s + 500) / k, (x * s + y * c + 500) / k) for x, y in axis], fill=1)
    base = base.tobytes()
    pal = [*CREAM, *INK, *RED]

    out = []
    for f in range(frames):
        shift = round(f * w / frames)
        buf = bytearray(base)
        for i, row, col, rim in pixels:
            buf[i] = (plain if rim else tex)[row + (col - shift) % w]
        im = Image.frombytes("P", (work, work), bytes(buf))
        im.putpalette(pal)
        small = im.convert("RGB").resize((size, size), Image.LANCZOS)
        out.append(small.quantize(32, dither=Image.Dither.NONE))
    out[0].save(OUT / "eksen-logo-f-donen.gif", save_all=True, append_images=out[1:],
                duration=ms, loop=0, optimize=True)
    sheet = Image.new("RGB", (size * 4, size * 2))
    for n in range(8):
        sheet.paste(out[n * frames // 8].convert("RGB"), (n % 4 * size, n // 4 * size))
    return sheet


def font(size, weight):
    f = ImageFont.truetype(str(FONT), size)
    f.set_variation_by_axes([weight])
    return f


def banner(W=1280, H=640, ss=2):
    im = Image.new("RGB", (W * ss, H * ss), CREAM)
    d = ImageDraw.Draw(im)
    S = lambda pts: [(x * ss, y * ss) for x, y in pts]
    # logo: sol tarafta, 1000'lik logo uzayından ölçekle
    scale, cx, cy = .74, 318, 320
    c, s = math.cos(TILT), math.sin(TILT)
    T = lambda x, y: (cx + ((x - 500) * c - (y - 500) * s) * scale,
                      cy + ((x - 500) * s + (y - 500) * c) * scale)
    P = lambda pts, col: d.polygon(S([T(*p) for p in pts]), fill=col)
    P([(371, 150), (389, 150), (389, 850), (371, 850)], INK)
    for start, col in ((90, INK), (-90, RED)):
        P([(500 + R * math.cos(math.radians(start + a)), 500 + R * math.sin(math.radians(start + a)))
           for a in range(181)], col)
    for poly in E_SHAPE:
        P(poly, CREAM)
    x = 600
    d.text((x * ss, 318 * ss), "E.K.S.E.N", font=font(132 * ss, 700), fill=INK, anchor="ls")
    d.rectangle(S([(x + 6, 350), (x + 150, 362)]), fill=RED)
    small = font(33 * ss, 400)
    for n, line in enumerate(["Etkileşimli Kontrol ve", "Sistem Erişim Noktası"]):
        d.text(((x + 4) * ss, (420 + n * 46) * ss), line, font=small, fill=INK, anchor="ls")
    im = im.resize((W, H), Image.LANCZOS)
    grain = Image.effect_noise((W, H), 22).convert("RGB")
    Image.blend(im, grain, .035).save(OUT / "eksen-banner.png")


if __name__ == "__main__":
    import sys
    banner()
    sheet = gif()
    if len(sys.argv) > 1:
        sheet.resize((sheet.width // 2, sheet.height // 2)).save(sys.argv[1])
