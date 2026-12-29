# Tries ECMWF open data downloads at 0.25 and 0.1 degrees with the official client.
import os, time, traceback
from ecmwf.opendata import Client
import eccodes
for res in ['0p25', '0p1']:
    try:
        c = Client(source='ecmwf', model='ifs', resol=res)
        when = c.latest(type='fc', step=144, param='2t')
        print(res, 'latest run', when)
        for params in [['2t', '2d', '10u', '10v', 'msl', 'tp', 'tcc', 'sf'], ['2t']]:
            t = time.time()
            try:
                r = c.retrieve(date=when, type='fc', step=[3], param=params, target=f'/tmp/{res}.grib2')
                print(res, params, 'ok', os.path.getsize(f'/tmp/{res}.grib2'), 'bytes', round(time.time() - t, 1), 's', getattr(r, 'urls', None))
                with open(f'/tmp/{res}.grib2', 'rb') as f:
                    while True:
                        h = eccodes.codes_grib_new_from_file(f)
                        if h is None: break
                        print('  ', eccodes.codes_get(h, 'shortName'), eccodes.codes_get(h, 'Ni'), eccodes.codes_get(h, 'Nj'),
                              eccodes.codes_get(h, 'iDirectionIncrementInDegrees'), eccodes.codes_get(h, 'stepRange'), eccodes.codes_get(h, 'packingType'))
                        eccodes.codes_release(h)
                break
            except Exception as e:
                print(res, params, 'failed', repr(e)[:300])
    except Exception:
        print(res, 'error'); traceback.print_exc()
