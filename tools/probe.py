# Lists what ECMWF open data offers for the newest run, at 0.25 and 0.1 degrees.
import re, urllib.request, datetime as dt
base = 'https://data.ecmwf.int/forecasts/'
def get(u, n=None):
    req = urllib.request.Request(u, headers={'User-Agent': 'sahab-weather-map'})
    if n: req.add_header('Range', f'bytes=0-{n}')
    return urllib.request.urlopen(req, timeout=60).read().decode('utf-8', 'replace')
days = sorted(set(re.findall(r'href="(\d{8})/"', get(base))))[-2:]
print('days', days)
for d in reversed(days):
    runs = sorted(set(re.findall(r'href="(\d\dz)/"', get(base + d + '/'))))
    print(d, runs)
    for r in reversed(runs):
        u = f'{base}{d}/{r}/ifs/'
        try: print(u, sorted(set(re.findall(r'href="([^"?]+)"', get(u))))[:20])
        except Exception as e: print(u, e); continue
        for res in ['0p25', '0p1']:
            try:
                lst = get(f'{u}{res}/')
                print(res, sorted(set(re.findall(r'href="([^"?]+)"', lst))))
                ol = get(f'{u}{res}/oper/')
                names = sorted(set(re.findall(r'href="[^"]*/([^"/]+)"', ol)))
                print(res, 'oper files', len(names), names[:12], names[-6:])
                idx = [x for x in names if x.endswith('.index')]
                if idx:
                    t = get(f'{u}{res}/oper/' + idx[min(3, len(idx)-1)])
                    print('index', idx[min(3, len(idx)-1)])
                    params = sorted(set(re.findall(r'"param": "([^"]+)"', t)))
                    print('params', params)
                    print(t.splitlines()[0][:400])
            except Exception as e: print(res, e)
        break
    break
