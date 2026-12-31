"""Builds Sahab's wide forecast map from ECMWF open data (CC BY 4.0).

For each resolution (0.25 and 0.1 degrees) it takes the newest IFS run and the earlier runs still
online, cuts out the region from Egypt to Iraq and from Turkey to Saudi Arabia, and writes:
  web/data/<res>/meta.json   grid, times and how to read the pictures
  web/data/<res>/<key>.png   one grey picture per field, frames side by side, one value per pixel
  web/data/<res>/precip.bin  the rain codes again as raw bytes, [frame][row][column], for the push service

Rows are spaced evenly on the map (Web Mercator), as the apps draw them.
Run: python tools/build_map.py 0p25 0p1
"""
import concurrent.futures as cf
import datetime as dt
import json
import math
import os
import sys
import tempfile
import time

import eccodes
import numpy as np
from ecmwf.opendata import Client
from PIL import Image

LON0, LON1, LAT0, LAT1 = 24.0, 50.0, 14.0, 42.0   # west, east, south, north
PARAMS = ['2t', '2d', '10u', '10v', 'msl', 'tp', 'tcc', 'sf']
STEP = 3          # hours between frames
AHEAD = 144       # hours ahead from the newest run
PAST_RUNS = 12    # earlier runs (6 hours apart) for the last three days
COLS = 8          # frames per row in each picture
OUT = os.path.join(os.path.dirname(__file__), '..', 'web', 'data')

# How each field is stored as one byte: value = (byte - add) * mul, except precipitation.
CODES = {
    'temp': dict(add=80, mul=0.5), 'feel': dict(add=80, mul=0.5), 'dew': dict(add=80, mul=0.5),
    'cloud': dict(add=0, mul=100 / 255), 'pres': dict(add=-1880, mul=0.5),
    'u': dict(add=128, mul=0.8), 'v': dict(add=128, mul=0.8),
    # 0 none; 1..127 rain and 128..255 snow, in mm/h on a square-root scale up to 60.
    'precip': dict(kind='precip', top=60.0),
}


def log(*a):
    print(time.strftime('%H:%M:%S'), *a, flush=True)


def merc_y(lat):
    r = math.radians(max(-85, min(85, lat)))
    return (1 - math.log(math.tan(r) + 1 / math.cos(r)) / math.pi) / 2


def merc_lat(y):
    return math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y))))


class Region:
    """The cut-out and its rows, spaced evenly on the map."""

    def __init__(self, inc):
        self.inc = inc
        self.nx = int(round((LON1 - LON0) / inc)) + 1
        self.ny = int(round((LAT1 - LAT0) / inc)) + 1
        self.lons = [LON0 + i * inc for i in range(self.nx)]
        y0, y1 = merc_y(LAT1), merc_y(LAT0)
        self.ys = [y0 + (y1 - y0) * j / (self.ny - 1) for j in range(self.ny)]
        self.lats = [merc_lat(y) for y in self.ys]

    def cut(self, values, ni, nj, lat_first, lon_first, d):
        """From a global field (north to south rows), the region with rows on the map's spacing."""
        g = values.reshape(nj, ni)
        i0 = int(round(((LON0 - lon_first) % 360) / d))
        cols = (np.arange(self.nx) + i0) % ni
        rows = (lat_first - np.array(self.lats)) / d          # fractional source row of each output row
        r0 = np.clip(np.floor(rows).astype(int), 0, nj - 2)
        t = (rows - r0)[:, None]
        a = g[r0][:, cols]
        b = g[r0 + 1][:, cols]
        return (a * (1 - t) + b * t).astype(np.float32)


def read_grib(path, region):
    out = {}
    with open(path, 'rb') as f:
        while True:
            h = eccodes.codes_grib_new_from_file(f)
            if h is None:
                break
            try:
                name = eccodes.codes_get(h, 'shortName')
                ni, nj = eccodes.codes_get(h, 'Ni'), eccodes.codes_get(h, 'Nj')
                lat1 = eccodes.codes_get(h, 'latitudeOfFirstGridPointInDegrees')
                lon1 = eccodes.codes_get(h, 'longitudeOfFirstGridPointInDegrees')
                d = eccodes.codes_get(h, 'iDirectionIncrementInDegrees')
                vals = eccodes.codes_get_values(h)
                out[name] = region.cut(vals, ni, nj, lat1, lon1, d)
            finally:
                eccodes.codes_release(h)
    return out


def fetch(client, run, steps, region, tmp):
    """Downloads the steps of one run; returns {step: {param: field}} for those that came."""
    res = {}

    def one(step):
        path = os.path.join(tmp, f'{run:%Y%m%d%H}-{step}.grib2')
        for attempt in range(3):
            try:
                client.retrieve(date=run.strftime('%Y%m%d'), time=run.hour, type='fc', step=step, param=PARAMS, target=path)
                f = read_grib(path, region)
                os.remove(path)
                return step, f
            except Exception as e:
                log('retry', run, step, repr(e)[:160])
                time.sleep(5 + 10 * attempt)
        return step, None

    with cf.ThreadPoolExecutor(4) as ex:
        for step, f in ex.map(one, steps):
            if f and all(p in f for p in PARAMS):
                res[step] = f
    return res


def frames_for(res_name, region):
    client = Client(source='ecmwf', model='ifs', resol=res_name)
    newest = client.latest(type='fc', step=AHEAD, param='2t')
    log(res_name, 'newest run', newest)
    tmp = tempfile.mkdtemp()
    frames = {}   # valid time -> (fields at that time, precip rate, snow rate)

    def add(run, got):
        for step in sorted(got):
            prev = got.get(step - STEP)
            if prev is None and step != STEP:
                continue
            f = got[step]
            tp0 = prev['tp'] if prev is not None else 0
            sf0 = prev['sf'] if prev is not None else 0
            rain = np.maximum(0, (f['tp'] - tp0) * 1000 / STEP)     # m per 3 h -> mm/h
            snow = np.maximum(0, (f['sf'] - sf0) * 1000 / STEP)
            t = run + dt.timedelta(hours=step)
            if t not in frames:          # the newest run wins where runs overlap
                frames[t] = (f, rain, snow)

    # The newest run, from 3 hours on.
    got = fetch(client, newest, list(range(STEP, AHEAD + 1, STEP)), region, tmp)
    add(newest, got)
    log(res_name, 'newest run frames', len(got))
    # Earlier runs: their first two frames fill the past three days.
    for k in range(1, PAST_RUNS + 1):
        run = newest - dt.timedelta(hours=6 * k)
        got = fetch(client, run, [STEP, 2 * STEP], region, tmp)
        add(run, got)
        log(res_name, 'past run', run, 'frames', len(got))
    return newest, frames


def feels_like(t, d, u, v):
    """Apparent temperature (Steadman), as Open-Meteo gives it."""
    e = 6.105 * np.exp(17.27 * d / (237.7 + d))
    ws = np.sqrt(u * u + v * v)
    return t + 0.33 * e - 0.70 * ws - 4.0


def encode(key, x):
    c = CODES[key]
    if c.get('kind') == 'precip':
        rain, snow = x
        total = rain + snow
        lvl = np.sqrt(np.clip(total, 0, c['top']) / c['top'])
        code = np.where(snow >= 0.5 * np.maximum(rain, 1e-9), 128 + np.round(lvl * 127), 1 + np.round(lvl * 126))
        code = np.where(total < 0.05, 0, code)
        return np.clip(code, 0, 255).astype(np.uint8)
    return np.clip(np.round(x / c['mul'] + c['add']), 0, 255).astype(np.uint8)


def build(res_name):
    inc = {'0p25': 0.25, '0p1': 0.1}[res_name]
    region = Region(inc)
    newest, frames = frames_for(res_name, region)
    times = sorted(frames)
    if len(times) < 10:
        raise RuntimeError(f'only {len(times)} frames for {res_name}')
    fields = {k: [] for k in CODES}
    for t in times:
        f, rain, snow = frames[t]
        tc, dc = f['2t'] - 273.15, f['2d'] - 273.15
        u, v = f['10u'] * 3.6, f['10v'] * 3.6        # m/s -> km/h
        fields['temp'].append(encode('temp', tc))
        fields['dew'].append(encode('dew', dc))
        fields['feel'].append(encode('feel', feels_like(tc, dc, f['10u'], f['10v'])))
        fields['cloud'].append(encode('cloud', f['tcc'] * 100))
        fields['pres'].append(encode('pres', f['msl'] / 100))
        fields['u'].append(encode('u', u))
        fields['v'].append(encode('v', v))
        fields['precip'].append(encode('precip', (rain, snow)))
    out = os.path.join(OUT, res_name)
    os.makedirs(out, exist_ok=True)
    n = len(times)
    rows = math.ceil(n / COLS)
    sizes = {}
    for key, frs in fields.items():
        sheet = np.zeros((rows * region.ny, COLS * region.nx), np.uint8)
        for i, a in enumerate(frs):
            r, c = divmod(i, COLS)
            sheet[r * region.ny:(r + 1) * region.ny, c * region.nx:(c + 1) * region.nx] = a
        path = os.path.join(out, key + '.png')
        Image.fromarray(sheet, 'L').save(path, optimize=True)
        sizes[key] = os.path.getsize(path)
    # Rain as plain bytes, frame after frame, row after row: the push service reads one place's values
    # straight from it, with no picture to decode.
    with open(os.path.join(out, 'precip.bin'), 'wb') as fp:
        for a in fields['precip']:
            fp.write(np.ascontiguousarray(a, np.uint8).tobytes())
    sizes['precip_bin'] = os.path.getsize(os.path.join(out, 'precip.bin'))
    meta = {
        'source': 'ECMWF IFS open data, CC BY 4.0', 'res': res_name, 'km': 9 if res_name == '0p1' else 25,
        'run': newest.strftime('%Y-%m-%dT%H:%MZ'), 'built': dt.datetime.utcnow().strftime('%Y-%m-%dT%H:%MZ'),
        'nx': region.nx, 'ny': region.ny, 'lon0': LON0, 'lon1': LON1, 'lat0': region.lats[0], 'lat1': region.lats[-1],
        'cols': COLS, 'times': [int(t.replace(tzinfo=dt.timezone.utc).timestamp()) for t in times],
        'codes': CODES, 'files': {**{k: k + '.png' for k in fields}, 'precip_bin': 'precip.bin'}, 'bytes': sizes,
    }
    with open(os.path.join(out, 'meta.json'), 'w') as fp:
        json.dump(meta, fp, separators=(',', ':'))
    log(res_name, 'written', n, 'frames', sizes)


if __name__ == '__main__':
    failed = []
    for r in sys.argv[1:] or ['0p25', '0p1']:
        try:
            build(r)
        except Exception as e:
            log('FAILED', r, repr(e))
            failed.append(r)
    with open(os.path.join(OUT, 'failed.txt') if os.path.isdir(OUT) else os.devnull, 'w') as fp:
        fp.write('\n'.join(failed))
    sys.exit(0)
