#!/usr/bin/env bash
# Copies the map data now on the live site into web/data for each resolution that was not built
# in this run, so a deploy never loses it.
set -u
site="https://balkurdi.github.io/sahab-weather/data"
for res in 0p25 0p1; do
  if [ -f "web/data/$res/meta.json" ] && ! grep -qx "$res" web/data/failed.txt 2>/dev/null; then continue; fi
  mkdir -p "web/data/$res"
  if curl -fsS "$site/$res/meta.json" -o "web/data/$res/meta.json"; then
    for f in $(python3 -c "import json,sys;print(' '.join(json.load(open(sys.argv[1]))['files'].values()))" "web/data/$res/meta.json"); do
      curl -fsS "$site/$res/$f" -o "web/data/$res/$f" || echo "missing $res/$f"
    done
    echo "kept live $res"
  else
    rm -rf "web/data/$res"; echo "no live $res yet"
  fi
done
rm -f web/data/failed.txt
