from PIL import Image, ImageDraw, ImageFont, ImageFilter
import math, sys
S = 1024
F = '/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf'

def lerp(a, b, t): return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

def gradient(size):
    # Day at the top left (warm), night at the bottom right (deep blue), with a soft dusk line between.
    g = Image.new('RGB', (size, size))
    px = g.load()
    d0, d1 = (255, 176, 70), (250, 110, 110)
    n0, n1 = (62, 70, 190), (18, 24, 78)
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * size)
            day = lerp(d0, d1, min(1, t / 0.5))
            night = lerp(n0, n1, max(0, (t - 0.5) / 0.5))
            m = min(1, max(0, (t - 0.38) / 0.24)); m = m * m * (3 - 2 * m)
            px[x, y] = lerp(day, night, m)
    return g

def star(d, cx, cy, r, fill):
    pts = []
    for i in range(8):
        a = math.pi / 4 * i - math.pi / 2
        rr = r if i % 2 == 0 else r * 0.32
        pts.append((cx + rr * math.cos(a), cy + rr * math.sin(a)))
    d.polygon(pts, fill=fill)

def cloud(d, cx, cy, w, fill):
    h = w * 0.5
    r1, r2, r3 = w * 0.22, w * 0.3, w * 0.2
    d.ellipse([cx - w*0.33 - r1, cy - r1*0.6 - r1, cx - w*0.33 + r1, cy - r1*0.6 + r1], fill=fill)
    d.ellipse([cx - w*0.05 - r2, cy - h*0.55 - r2, cx - w*0.05 + r2, cy - h*0.55 + r2], fill=fill)
    d.ellipse([cx + w*0.27 - r3, cy - h*0.25 - r3, cx + w*0.27 + r3, cy - h*0.25 + r3], fill=fill)
    d.rounded_rectangle([cx - w/2, cy - h*0.3, cx + w/2, cy + h*0.42], radius=h*0.36, fill=fill)

def drop(d, cx, cy, r, fill):
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=fill)
    d.polygon([(cx - r*0.92, cy - r*0.35), (cx, cy - r*2.3), (cx + r*0.92, cy - r*0.35)], fill=fill)

def make(size, rounded_square=False, pad=0):
    k = 2
    W = size * k
    bg = gradient(W // 4).resize((W, W), Image.BICUBIC)
    mask = Image.new('L', (W, W), 0)
    md = ImageDraw.Draw(mask)
    if rounded_square: md.rectangle([0, 0, W, W], fill=255)
    else: md.ellipse([pad*k, pad*k, W - pad*k, W - pad*k], fill=255)
    im = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    im.paste(bg, (0, 0), mask)
    d = ImageDraw.Draw(im)
    u = W / 100.0
    # Sun behind the cloud, with a soft glow.
    glow = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([14*u, 10*u, 54*u, 50*u], fill=(255, 226, 120, 150))
    glow = glow.filter(ImageFilter.GaussianBlur(4*u))
    im.alpha_composite(glow)
    d = ImageDraw.Draw(im)
    d.ellipse([18*u, 14*u, 50*u, 46*u], fill=(255, 205, 60))
    # Night: a crescent moon and small stars.
    d = ImageDraw.Draw(im)
    for (x, y, r) in [(86, 44, 1.5), (90, 58, 2.0), (82, 70, 1.3), (78, 86, 1.8), (64, 92, 1.2), (91, 72, 1.2)]:
        star(d, x*u, y*u, r*u, (255, 255, 255))
    # Cloud with a light shadow.
    sh = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    cloud(ImageDraw.Draw(sh), 52*u, 53*u, 58*u, (30, 30, 90, 70))
    sh = sh.filter(ImageFilter.GaussianBlur(2.2*u))
    im.alpha_composite(sh)
    d = ImageDraw.Draw(im)
    cloud(d, 51*u, 50*u, 58*u, (255, 255, 255))
    # The name inside the cloud.
    fnt = ImageFont.truetype(F, int(17*u), layout_engine=ImageFont.Layout.RAQM)
    box = d.textbbox((0, 0), 'سُحُب', font=fnt, direction='rtl', language='ar')
    tw, th = box[2] - box[0], box[3] - box[1]
    d.text((51*u - tw/2 - box[0], 50.5*u - th/2 - box[1]), 'سُحُب', font=fnt, fill=(44, 62, 170), direction='rtl', language='ar')
    # Rain and lightning under the cloud.
    blue = (120, 220, 255)
    drop(d, 35*u, 76*u, 3.2*u, blue)
    drop(d, 67*u, 76*u, 3.2*u, blue)
    d.polygon([(52*u, 66*u), (44*u, 78*u), (50*u, 78*u), (46.5*u, 88*u), (58*u, 74*u), (51.5*u, 74*u), (55*u, 66*u)], fill=(255, 200, 40))
    return im.resize((size, size), Image.LANCZOS)

if __name__ == '__main__':
    make(1024).save('icon-preview.png')
    # Preview at phone sizes, side by side on a light and a dark wallpaper.
    sheet = Image.new('RGB', (900, 330), (238, 240, 246))
    dark = Image.new('RGB', (450, 330), (28, 30, 40)); sheet.paste(dark, (450, 0))
    for x0 in (0, 450):
        big = make(220); sheet.paste(big, (x0 + 30, 50), big)
        small = make(96); sheet.paste(small, (x0 + 290, 112), small)
        tiny = make(48); sheet.paste(tiny, (x0 + 395, 136), tiny)
    sheet.save('icon-sheet.png')
