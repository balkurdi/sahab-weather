from PIL import Image, ImageDraw, ImageFont, ImageFilter
import make_icon as M

def bg(W):
    im = M.gradient(W // 4).resize((W, W), Image.BICUBIC).convert('RGBA')
    d = ImageDraw.Draw(im); u = W / 100.0
    for (x, y, r) in [(86, 44, 1.5), (90, 58, 2.0), (82, 70, 1.3), (78, 86, 1.8), (64, 92, 1.2), (91, 72, 1.2)]:
        M.star(d, x*u, y*u, r*u, (255, 255, 255))
    return im

def fg(W):
    im = Image.new('RGBA', (W, W), (0, 0, 0, 0)); u = W / 100.0
    glow = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([14*u, 10*u, 54*u, 50*u], fill=(255, 226, 120, 150))
    im.alpha_composite(glow.filter(ImageFilter.GaussianBlur(4*u)))
    d = ImageDraw.Draw(im)
    d.ellipse([18*u, 14*u, 50*u, 46*u], fill=(255, 205, 60))
    sh = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    M.cloud(ImageDraw.Draw(sh), 52*u, 53*u, 58*u, (30, 30, 90, 70))
    im.alpha_composite(sh.filter(ImageFilter.GaussianBlur(2.2*u)))
    d = ImageDraw.Draw(im)
    M.cloud(d, 51*u, 50*u, 58*u, (255, 255, 255))
    fnt = ImageFont.truetype(M.F, int(17*u), layout_engine=ImageFont.Layout.RAQM)
    box = d.textbbox((0, 0), 'سُحُب', font=fnt, direction='rtl', language='ar')
    tw, th = box[2]-box[0], box[3]-box[1]
    d.text((51*u - tw/2 - box[0], 50.5*u - th/2 - box[1]), 'سُحُب', font=fnt, fill=(44, 62, 170), direction='rtl', language='ar')
    blue = (120, 220, 255)
    M.drop(d, 35*u, 76*u, 3.2*u, blue); M.drop(d, 67*u, 76*u, 3.2*u, blue)
    d.polygon([(52*u, 66*u), (44*u, 78*u), (50*u, 78*u), (46.5*u, 88*u), (58*u, 74*u), (51.5*u, 74*u), (55*u, 66*u)], fill=(255, 200, 40))
    return im

def scaled(img, f):
    W = img.size[0]; n = int(W * f)
    out = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    out.alpha_composite(img.resize((n, n), Image.LANCZOS), ((W - n)//2, (W - n)//2))
    return out

def square(size, f=0.9):
    W = size * 2
    im = bg(W); im.alpha_composite(scaled(fg(W), f))
    return im.resize((size, size), Image.LANCZOS)

if __name__ == '__main__':
    import sys
    R = '/home/claude/sahab-weather/'
    # Android adaptive layers, 108dp at xxxhdpi = 432px. Foreground shrunk into the safe zone.
    bg(864).resize((432, 432), Image.LANCZOS).save(R + 'app/src/main/res/drawable-nodpi/ic_launcher_bg.png')
    scaled(fg(864), 0.8).resize((432, 432), Image.LANCZOS).save(R + 'app/src/main/res/drawable-nodpi/ic_launcher_fg.png')
    for s in (180, 192, 512):
        square(s, 0.86 if s == 512 else 0.92).convert('RGB').save(R + f'web/icon-{s}.png')
    # Preview of how the launchers crop them.
    prev = Image.new('RGB', (760, 260), (238, 240, 246))
    a = bg(864); a.alpha_composite(scaled(fg(864), 0.8)); a = a.resize((200, 200), Image.LANCZOS)
    m = Image.new('L', (200, 200), 0); ImageDraw.Draw(m).rounded_rectangle([0, 0, 199, 199], radius=70, fill=255)
    prev.paste(a, (30, 30), m)
    m2 = Image.new('L', (200, 200), 0); ImageDraw.Draw(m2).ellipse([0, 0, 199, 199], fill=255)
    prev.paste(a, (280, 30), m2)
    i = Image.open(R + 'web/icon-180.png').resize((200, 200), Image.LANCZOS)
    m3 = Image.new('L', (200, 200), 0); ImageDraw.Draw(m3).rounded_rectangle([0, 0, 199, 199], radius=45, fill=255)
    prev.paste(i, (530, 30), m3)
    prev.save('apply-preview.png')
