'use strict';
// Sahab, web version: forecast for a place, alerts and advice, a log of every check, and an animated weather map.
// Data: Open-Meteo (forecast, air quality, place search), OpenStreetMap Nominatim (place names),
// RainViewer (radar), EUMETSAT Meteosat (satellite pictures), OpenStreetMap (map).
{
const $ = id => document.getElementById(id);
const store = {
  get(k, d) { try { const v = localStorage.getItem('sahab.' + k); return v == null ? d : JSON.parse(v); } catch (e) { return d; } },
  set(k, v) { try { localStorage.setItem('sahab.' + k, JSON.stringify(v)); } catch (e) { } },
};
// Language: Arabic or English, chosen in the menu. Arabic is the default on an Arabic phone.
const LANG = store.get('lang', (navigator.language || 'ar').toLowerCase().startsWith('ar') ? 'ar' : 'en');
const S = SAHAB_TEXT[LANG] || SAHAB_TEXT.ar;
const RTL = LANG === 'ar';
const LOC = RTL ? 'ar-u-nu-latn' : 'en-US';
document.documentElement.lang = LANG;
document.documentElement.dir = RTL ? 'rtl' : 'ltr';
document.title = S.appName;
const AMMAN = { key: 'amman', name: S.amman, lat: 31.9539, lon: 35.9106 };
const pname = p => (p.key === 'amman' || p.name === 'عمّان' || p.name === 'Amman') ? S.amman : p.name;
const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const r0 = v => Math.round(v);
// Fahrenheit when chosen in Settings; the forecast itself is always in Celsius.
const FAHR = store.get('fahr', false) === true;
const deg = v => (v == null || isNaN(v)) ? '—' : r0(FAHR ? v * 9 / 5 + 32 : v) + '°';
const SEP = RTL ? '، ' : ', ';

// ---------- Weather words ----------
const WMO = S.wmo;
const kind = c => c === 0 ? 'clear' : c === 1 ? 'few' : c === 2 ? 'partly' : c === 3 ? 'cloudy'
  : (c === 45 || c === 48) ? 'fog' : [51, 53, 55].includes(c) ? 'drizzle' : [56, 57, 66, 67].includes(c) ? 'sleet'
  : [61, 63, 80, 81].includes(c) ? 'rain' : [65, 82].includes(c) ? 'heavy' : [71, 73, 75, 77, 85, 86].includes(c) ? 'snow'
  : [95, 96, 99].includes(c) ? 'thunder' : 'cloudy';
const windDir = d => isNaN(d) ? '' : S.windDirs[Math.floor(((d + 22.5) % 360) / 45)];
function fmtTime(t, tz, opts) {
  return new Intl.DateTimeFormat(LOC, Object.assign({ timeZone: tz || undefined }, opts)).format(new Date(t * 1000));
}
const hhmm = (t, tz) => fmtTime(t, tz, { hour: 'numeric', minute: '2-digit' });
function ago(sec) { const m = Math.floor(sec / 60); return S.ago(m, Math.floor(m / 60)); }
function rateWord(mmQuarter, snow) {
  const r = mmQuarter * 4;
  if (snow) return r < 0.5 ? S.lightSnow : r < 2.5 ? S.snow : S.heavySnow;
  return r < 0.5 ? S.drizzle : r < 2.5 ? S.lightRain : r < 7.6 ? S.modRain : S.heavyRain;
}
const WET = 0.05;
const minutesWord = sec => S.inMinutes(Math.round(sec / 60 / 5) * 5);
function nextHours(f, now) {
  const ahead = f.quarters.filter(q => q.t + 900 > now).slice(0, 8);
  if (!ahead.length) return [S.noNextData, false];
  const snow = ahead.some(q => kind(q.code) === 'snow') || kind(f.cur.code) === 'snow';
  const wetNow = f.cur.precip > 0.05 || ahead[0].precip >= WET;
  if (!wetNow) {
    const i = ahead.findIndex(q => q.precip >= WET);
    if (i < 0) return [S.dryNext, false];
    const rest = ahead.slice(i);
    const stop = rest.findIndex(q => q.precip < WET);
    return [S.starts(rateWord(Math.max(...rest.map(q => q.precip)), snow), minutesWord(ahead[i].t - now), stop > 0 ? stop * 15 : 0), true];
  }
  const stop = ahead.findIndex(q => q.precip < WET);
  const word = rateWord(Math.max(...ahead.map(q => q.precip)), snow);
  if (stop < 0) return [S.continues(word), true];
  return [S.stops(word, minutesWord(ahead[stop].t - now)), true];
}
function quarterIsEstimate(lat, lon) {
  const na = lat >= 20 && lat <= 62 && lon >= -135 && lon <= -52;
  const ce = lat >= 42 && lat <= 56 && lon >= -6 && lon <= 20;
  return !(na || ce);
}

// ---------- Colours ----------
function ramp(v, stops, cols) {
  if (v <= stops[0]) return cols[0];
  for (let i = 1; i < stops.length; i++) {
    if (v <= stops[i]) {
      const f = (v - stops[i - 1]) / (stops[i] - stops[i - 1]);
      const a = cols[i - 1], b = cols[i];
      return [0, 1, 2, 3].map(k => a[k] + (b[k] - a[k]) * f);
    }
  }
  return cols[cols.length - 1];
}
const hex = (h, a) => [parseInt(h.slice(1, 3), 16), parseInt(h.slice(3, 5), 16), parseInt(h.slice(5, 7), 16), a];
const T_STOPS = [-20, -5, 5, 12, 20, 28, 36, 45];
const T_COLS = ['#6a3d9a', '#3a5fcd', '#2fa4d8', '#3cc29a', '#e6d84a', '#f59b33', '#e2463a', '#8e1b3a'];
const C = {
  light: true,
  temp: v => isNaN(v) ? null : ramp(v, T_STOPS, T_COLS.map(h => hex(h, 150))),
  tempSolid: v => ramp(v, T_STOPS, T_COLS.map(h => hex(h, 255))),
  // Rain in mm per hour: a blue haze for light rain, pink for moderate, orange and yellow for heavy, white for extreme.
  rain: v => (isNaN(v) || v < 0.1) ? null : ramp(v, [0.1, 0.6, 2, 4, 8, 16, 32],
    [hex('#7fa6dc', 100), hex('#3f73c8', 165), hex('#8a5cc0', 185), hex('#e8607e', 205), hex('#f39a4a', 220), hex('#ffe04a', 235), hex('#ffffff', 245)]),
  snow: v => v < 0.1 ? null : ramp(v, [0.1, 0.5, 2, 5, 12], [hex('#d8e6ff', 96), hex('#c8d8ff', 156), hex('#e6b4ff', 180), hex('#f08ce6', 200), hex('#ffffff', 220)]),
  precip: v => isNaN(v) ? null : v < 0 ? C.snow(-v) : C.rain(v),
  cloud: v => (isNaN(v) || v < 5) ? null : C.light ? [90, 102, 120, Math.min(100, v) * 1.5] : [220, 227, 236, Math.min(100, v) * 1.9],
  cloudUnder: v => { const c = C.cloud(v); return c && [c[0], c[1], c[2], c[3] * 0.45]; },
  wind: v => isNaN(v) ? null : ramp(v, [0, 10, 20, 35, 50, 70, 100],
    [hex('#365ca8', 48), hex('#32a0c8', 112), hex('#3cc29a', 140), hex('#e6d84a', 156), hex('#f59b33', 170), hex('#e2463a', 180), hex('#b43cc8', 190)]),
  uv: v => (isNaN(v) || v < 0.5) ? null : ramp(v, [0.5, 3, 6, 8, 11], [hex('#3ea72d', 128), hex('#fff300', 153), hex('#f18b00', 166), hex('#e53210', 176), hex('#b567a4', 184)]),
  pres: v => isNaN(v) ? null : ramp(v, [985, 1000, 1013, 1025, 1040], [hex('#3a3fb0', 160), hex('#3a8fd8', 140), hex('#e6eef5', 80), hex('#f0a040', 140), hex('#d04030', 160)]),
  aqi: v => isNaN(v) ? null : ramp(v, [0, 50, 100, 150, 200, 300], [hex('#00e400', 80), hex('#ffff00', 128), hex('#ff7e00', 153), hex('#ff0000', 166), hex('#8f3f97', 176), hex('#7e0023', 190)]),
  dust: v => (isNaN(v) || v < 20) ? null : ramp(v, [20, 50, 100, 250, 600, 1500], [hex('#e8c890', 48), hex('#e0b070', 112), hex('#d89a50', 153), hex('#c87d3c', 176), hex('#a85a28', 196), hex('#7a3a1a', 210)]),
};

// ---------- Network ----------
async function getJSON(url, ms = 25000) {
  const ctl = new AbortController();
  const t = setTimeout(() => ctl.abort(), ms);
  try {
    const r = await fetch(url, { signal: ctl.signal });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return await r.json();
  } finally { clearTimeout(t); }
}
const f4 = v => v.toFixed(4);

async function fetchForecast(p) {
  const url = 'https://api.open-meteo.com/v1/forecast?latitude=' + f4(p.lat) + '&longitude=' + f4(p.lon) +
    '&current=temperature_2m,apparent_temperature,relative_humidity_2m,is_day,precipitation,weather_code,cloud_cover,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl' +
    '&minutely_15=precipitation,weather_code&forecast_minutely_15=12&past_minutely_15=1' +
    '&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code,cloud_cover,wind_speed_10m,uv_index,is_day&forecast_hours=48&past_hours=1' +
    '&daily=weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,apparent_temperature_min,precipitation_sum,snowfall_sum,precipitation_probability_max,sunrise,sunset,uv_index_max,wind_speed_10m_max,wind_gusts_10m_max' +
    '&forecast_days=10&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh';
  const o = await getJSON(url);
  const c = o.current, m = o.minutely_15 || { time: [] }, h = o.hourly, d = o.daily;
  const n = v => v == null ? NaN : v;
  const dv = (k, i) => n((d[k] || [])[i]);
  return {
    tz: o.timezone, fetched: Date.now(),
    cur: {
      t: c.time, temp: n(c.temperature_2m), feel: n(c.apparent_temperature), hum: c.relative_humidity_2m, day: c.is_day === 1,
      precip: n(c.precipitation) || 0, code: c.weather_code, cloud: c.cloud_cover, wind: n(c.wind_speed_10m),
      dir: n(c.wind_direction_10m), gust: n(c.wind_gusts_10m), pres: n(c.pressure_msl),
    },
    quarters: m.time.map((t, i) => ({ t, precip: m.precipitation[i] || 0, code: (m.weather_code || [])[i] || 0 })),
    hours: h.time.map((t, i) => ({
      t, temp: n(h.temperature_2m[i]), feel: n(h.apparent_temperature[i]), precip: h.precipitation[i] || 0,
      prob: h.precipitation_probability[i] || 0, code: h.weather_code[i], cloud: h.cloud_cover[i],
      wind: n(h.wind_speed_10m[i]), uv: n(h.uv_index[i]), day: h.is_day[i] === 1,
    })),
    days: d.time.map((t, i) => ({
      t, code: d.weather_code[i], max: dv('temperature_2m_max', i), min: dv('temperature_2m_min', i),
      feelMax: dv('apparent_temperature_max', i), feelMin: dv('apparent_temperature_min', i),
      precip: d.precipitation_sum[i] || 0, snow: dv('snowfall_sum', i) || 0, prob: d.precipitation_probability_max[i] || 0,
      rise: d.sunrise[i], set: d.sunset[i], uv: dv('uv_index_max', i), wind: dv('wind_speed_10m_max', i), gust: dv('wind_gusts_10m_max', i),
    })),
  };
}

// ---------- Places ----------
let places = store.get('places', [{ gps: true, name: 'gps' }, AMMAN]);
let sel = store.get('sel', 0);
let gpsPlace = store.get('gps', null);
const place = () => { const p = places[Math.min(sel, places.length - 1)]; return p.gps ? (gpsPlace || AMMAN) : p; };

function locate() {
  return new Promise(res => {
    if (!navigator.geolocation) return res(null);
    navigator.geolocation.getCurrentPosition(
      pos => res({ lat: pos.coords.latitude, lon: pos.coords.longitude, acc: pos.coords.accuracy }),
      () => res(null), { enableHighAccuracy: true, timeout: 15000, maximumAge: 5 * 60000 });
  });
}

// The neighbourhood and town for a point, from OpenStreetMap. Kept on the phone so each spot is looked up once.
async function nameFor(lat, lon) {
  const key = 'geo:' + LANG + ':' + lat.toFixed(3) + ',' + lon.toFixed(3);
  const kept = store.get(key, null);
  if (kept) return kept;
  try {
    const o = await getJSON('https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=16&lat=' + lat.toFixed(5) + '&lon=' + lon.toFixed(5) + '&accept-language=' + LANG, 12000);
    const a = o.address || {};
    const local = a.neighbourhood || a.suburb || a.quarter || a.hamlet || a.village || a.city_district;
    const town = a.city || a.town || a.village || a.municipality || a.county || a.state;
    const name = [local, town].filter((v, i, arr) => v && arr.indexOf(v) === i).join(SEP) || null;
    if (name) store.set(key, name);
    if (a.country_code) store.set('cc:' + lat.toFixed(1) + ',' + lon.toFixed(1), a.country_code.toUpperCase());
    return name;
  } catch (e) { return null; }
}
const coords = (lat, lon) => lat.toFixed(4) + ', ' + lon.toFixed(4);

// ---------- Which phone ----------
// Safari on iPhone says only "iPhone". Chrome on Android can tell the model number when asked.
const MODELS = { 'SM-S938': 'Samsung Galaxy S25 Ultra', 'SM-S936': 'Samsung Galaxy S25+', 'SM-S931': 'Samsung Galaxy S25', 'SM-S928': 'Samsung Galaxy S24 Ultra', 'SM-S918': 'Samsung Galaxy S23 Ultra' };
let DEVICE = (() => {
  const ua = navigator.userAgent;
  if (/iPhone/.test(ua)) return 'iPhone';
  if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) return 'iPad';
  const m = /Android[^;)]*;\s*([^;)]+?)(?:\s+Build|\))/.exec(ua);
  if (m && m[1] !== 'K') return m[1];
  if (/Android/.test(ua)) return 'Android';
  if (/Macintosh/.test(ua)) return 'Mac';
  if (/Windows/.test(ua)) return 'Windows';
  return 'Browser';
})();
if (navigator.userAgentData && navigator.userAgentData.getHighEntropyValues) {
  navigator.userAgentData.getHighEntropyValues(['model']).then(v => {
    if (!v.model) return;
    const k = Object.keys(MODELS).find(p => v.model.startsWith(p));
    DEVICE = k ? MODELS[k] + ' (' + v.model + ')' : v.model;
  }).catch(() => { });
}

// ---------- Log of checks, kept on this phone ----------
let checks = store.get('checks', []);
function logCheck(p0, p, f) {
  const e = { t: Date.now(), name: pname(p), lat: +p.lat.toFixed(5), lon: +p.lon.toFixed(5), gps: !!p0.gps && !!gpsPlace, acc: p0.gps && gpsPlace ? r0(gpsPlace.acc || 0) : null, device: DEVICE, temp: r0(f.cur.temp), code: f.cur.code };
  const last = checks[0];
  // A refresh within a minute at the same spot replaces the last line rather than adding one.
  if (last && e.t - last.t < 60000 && Math.abs(last.lat - e.lat) < 0.001 && Math.abs(last.lon - e.lon) < 0.001) checks[0] = e; else checks.unshift(e);
  checks = checks.slice(0, 500);
  store.set('checks', checks);
}
const whenLocal = t => new Intl.DateTimeFormat(LOC, { weekday: 'short', year: 'numeric', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }).format(new Date(t));
function checkLine(e) {
  const how = e.gps ? S.gpsWord + (e.acc ? ' ±' + e.acc + ' m' : '') : S.savedPlace;
  return whenLocal(e.t) + ' · ' + e.name + ' · ' + coords(e.lat, e.lon) + ' (' + how + ') · ' + e.device + ' · ' + deg(e.temp) + ' ' + (WMO[e.code] || '');
}

// ---------- Home screen ----------
let fc = null;

async function refresh() {
  $('updated').textContent = S.updating;
  const p0 = places[Math.min(sel, places.length - 1)];
  if (p0.gps) {
    const g = await locate();
    if (g) {
      const known = gpsPlace && gpsPlace.lang === LANG && gpsPlace.name && Math.abs(gpsPlace.lat - g.lat) < 0.003 && Math.abs(gpsPlace.lon - g.lon) < 0.003;
      gpsPlace = { name: known ? gpsPlace.name : (await nameFor(g.lat, g.lon)) || coords(g.lat, g.lon), lat: g.lat, lon: g.lon, acc: g.acc, lang: LANG, at: Date.now() };
      store.set('gps', gpsPlace);
      countCountry(g.lat, g.lon);
    }
  }
  const p = place();
  pushFollow(p);
  $('placeBtn').textContent = p0.gps ? (gpsPlace ? '📍 ' + gpsPlace.name : S.noLocation) : pname(p);
  try {
    fc = await fetchForecast(p);
    store.set('fc:' + f4(p.lat) + f4(p.lon), fc);
    logCheck(p0, p, fc);
  } catch (e) {
    fc = store.get('fc:' + f4(p.lat) + f4(p.lon), null);
    if (!fc) { $('updated').textContent = S.loadFailed; return; }
  }
  // The analysis comes from its own service, so it shows even when the forecast could not be renewed.
  loadAnalysis(p, fc.tz || 'Asia/Amman');
  render();
}

function render() {
  const f = fc, now = Date.now() / 1000, p = place(), p0 = places[Math.min(sel, places.length - 1)];
  $('updated').textContent = S.updated(hhmm(f.fetched / 1000, f.tz));
  countTemp(f.cur.temp);
  $('cond').textContent = WMO[f.cur.code] || '';
  const d0 = f.days[0];
  $('feel').textContent = S.feelLine(deg(f.cur.feel), deg(d0.max), deg(d0.min));
  $('hilo').textContent = '↑' + deg(d0.max) + '  ↓' + deg(d0.min);
  live.kind = kind(f.cur.code); live.day = f.cur.day;
  drawSymbol($('sym'), live.kind, live.day, MOVE ? nowSec() : -1);
  skyTheme(kind(f.cur.code), f.cur.day, f.cur.temp);
  renderAlerts(f);
  // Where this check was made.
  const gps = p0.gps && gpsPlace;
  $('checked').innerHTML = `<span class="pin">${ICON.pin}</span><span><b>${esc(S.checkedAt)}:</b> ${esc(pname(p))}<br><span class="dim">${coords(p.lat, p.lon)}` +
    (gps && gpsPlace.acc ? ' · ' + esc(S.accuracy(r0(gpsPlace.acc))) : '') + ' · ' + esc(whenLocal(f.fetched)) + ' · ' + esc(DEVICE) + '</span></span>';
  placeMarkerAt(p);
  renderAdvice(f, now);
  const [txt] = nextHours(f, now);
  $('next').textContent = txt;
  $('nextNote').textContent = quarterIsEstimate(p.lat, p.lon) ? S.estimateNote : '';
  drawNext(f, now);
  $('today').textContent = S.todayLine(WMO[d0.code] || '', deg(d0.max), deg(d0.min), d0.prob >= 20 ? d0.prob : 0);
  drawCurve(f, now, firstRender);
  drawHourly(f, now);
  renderDays(f);
  renderSun(f, now, firstRender);
  firstRender = false;
  const c = f.cur;
  const rows = [
    [S.humidity, c.hum + '%'], [S.wind, `${windDir(c.dir)} ${r0(c.wind)} ${S.kmh}`],
    [S.gusts, `${r0(c.gust)} ${S.kmh}`], [S.pressure, `${r0(c.pres)} ${S.hpa}`],
    [S.clouds, c.cloud + '%'], [S.uvToday, isNaN(d0.uv) ? '—' : r0(d0.uv)],
    [S.sunrise, hhmm(d0.rise, f.tz)], [S.sunset, hhmm(d0.set, f.tz)],
  ];
  $('details').innerHTML = rows.map(([a, b]) => `<div><span>${esc(a)}</span>${esc(b)}</div>`).join('');
}

// ---------- Motion: the live sky, the moving picture, the temperature curve, the sun ----------
// Everything stands still when the phone asks for less motion.
const MOVE = !(window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches);
const nowSec = () => (performance.now() / 1000) % 3600;
const live = { kind: 'clear', day: true };
let firstRender = true, shownTemp = null, tempAnim = 0;

// The temperature counts up (or down) to its new value.
function countTemp(to) {
  const el = $('temp');
  if (!MOVE || isNaN(to)) { el.textContent = deg(to); shownTemp = to; return; }
  const from = shownTemp == null ? 0 : shownTemp, t0 = performance.now(), id = ++tempAnim;
  if (Math.abs(from - to) < 0.5) { el.textContent = deg(to); shownTemp = to; return; }
  const step = ts => {
    if (id !== tempAnim) return;
    const k = Math.min(1, (ts - t0) / 900), e = 1 - Math.pow(1 - k, 3);
    el.textContent = deg(from + (to - from) * e);
    if (k < 1) requestAnimationFrame(step); else shownTemp = to;
  };
  requestAnimationFrame(step);
}

// Fixed scatter, so each drop and star keeps its own lane.
const rnd01 = (i, k) => { const v = Math.sin(i * 12.9898 + k * 78.233) * 43758.5453; return v - Math.floor(v); };

function drawSkyLayer(t) {
  const cv = $('skyLayer'); if (!cv) return;
  const w = cv.clientWidth, h = cv.clientHeight;
  if (!w || !h) return;
  if (cv._w !== w || cv._h !== h) { fitCanvas(cv, w, h); cv._w = w; cv._h = h; }
  const x = cv.getContext('2d');
  x.clearRect(0, 0, w, h);
  const k = live.kind, day = live.day;
  const wet = k === 'drizzle' || k === 'rain' || k === 'heavy' || k === 'thunder';
  // Stars on a clear or nearly clear night.
  if (!day && (k === 'clear' || k === 'few' || k === 'partly')) {
    for (let i = 0; i < 70; i++) {
      const tw = 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(t * (0.6 + rnd01(i, 3) * 1.4) + i));
      x.fillStyle = `rgba(255,255,255,${(tw * (0.35 + 0.47 * rnd01(i, 4))).toFixed(3)})`;
      x.beginPath(); x.arc(rnd01(i, 1) * w, rnd01(i, 2) * h * 0.6, 0.6 + rnd01(i, 5) * 1.2, 0, 7); x.fill();
    }
  }
  // Soft clouds drifting slowly across.
  if (k !== 'clear') {
    const n = k === 'few' ? 2 : k === 'partly' ? 3 : 5;
    x.fillStyle = (k === 'thunder' || k === 'heavy') ? 'rgba(27,42,94,.10)' : day ? 'rgba(255,255,255,.55)' : 'rgba(255,255,255,.09)';
    for (let i = 0; i < n; i++) {
      const size = w * (0.35 + 0.25 * rnd01(i, 7)), speed = 4 + 6 * rnd01(i, 8), span = w + size * 2;
      const cx = ((rnd01(i, 6) * span + t * speed) % span) - size, cy = h * (0.04 + 0.42 * rnd01(i, 9));
      x.beginPath(); x.ellipse(cx, cy, size * 0.5, size * 0.16, 0, 0, 7); x.fill();
      x.beginPath(); x.ellipse(cx - size * 0.03, cy - size * 0.11, size * 0.23, size * 0.17, 0, 0, 7); x.fill();
    }
  }
  // Rain streaks falling at a slight slant.
  if (wet) {
    const n = k === 'drizzle' ? 40 : k === 'rain' ? 80 : 130, len = k === 'drizzle' ? 8 : 16;
    x.strokeStyle = day ? 'rgba(61,107,255,.4)' : 'rgba(191,219,255,.33)'; x.lineWidth = 1.2; x.lineCap = 'round';
    x.beginPath();
    for (let i = 0; i < n; i++) {
      const speed = h * (0.7 + 0.5 * rnd01(i, 11));
      const y = ((rnd01(i, 12) * (h + len) + t * speed) % (h + len)) - len;
      const sx = rnd01(i, 10) * (w + h * 0.15) - y * 0.15;
      x.moveTo(sx, y); x.lineTo(sx - len * 0.15, y + len);
    }
    x.stroke();
  }
  // Snow drifting down and swaying.
  if (k === 'snow' || k === 'sleet') {
    x.fillStyle = day ? 'rgba(127,147,201,.6)' : 'rgba(255,255,255,.7)';
    const n = k === 'snow' ? 90 : 45;
    for (let i = 0; i < n; i++) {
      const speed = 18 + 26 * rnd01(i, 14), y = ((rnd01(i, 15) * (h + 20) + t * speed) % (h + 20)) - 10;
      x.beginPath(); x.arc(rnd01(i, 13) * w + Math.sin(t * 0.9 + i) * 10, y, 1.2 + 1.8 * rnd01(i, 16), 0, 7); x.fill();
    }
  }
  // A faint flash now and then in a storm.
  if (k === 'thunder') { const ph = t % 7; if (ph < 0.08 || (ph > 0.2 && ph < 0.26)) { x.fillStyle = 'rgba(255,255,255,.19)'; x.fillRect(0, 0, w, h); } }
}

// One loop for the live sky and the moving picture, paused while the page is hidden.
function liveLoop() {
  requestAnimationFrame(liveLoop);
  if (!MOVE || document.hidden || !fc) return;
  const t = nowSec();
  drawSkyLayer(t);
  drawSymbol($('sym'), live.kind, live.day, t);
}

// The next 24 hours as a temperature line coloured from cold blue to hot red, with rain bars under it.
function drawCurve(f, now, reveal) {
  const cv = $('curve'); if (!cv) return;
  const hs = f.hours.filter(h => h.t + 3600 > now).slice(0, 25);
  if (hs.length < 2) return;
  const w = cv.parentElement.clientWidth - 42, h = 170;
  const t0 = performance.now();
  const paint = grow => {
    const x = fitCanvas(cv, w, h);
    const padX = 14, top = 26, curveBot = h - 62, barTop = h - 46, barBot = h - 20;
    const px = i => { const v = padX + (w - 2 * padX) * i / (hs.length - 1); return RTL ? w - v : v; };
    const temps = hs.map(hr => hr.temp), lo = Math.min(...temps), hi = Math.max(...temps), span = Math.max(1, hi - lo);
    const py = v => curveBot - (v - lo) / span * (curveBot - top);
    const maxP = Math.max(2, ...hs.map(hr => hr.precip || 0)), bw = (w - 2 * padX) / hs.length * 0.6;
    hs.forEach((hr, i) => {
      if (hr.precip >= 0.1) {
        const bh = Math.max(2, (hr.precip / maxP) * (barBot - barTop));
        x.fillStyle = `rgba(90,167,255,${(0.35 + 0.65 * Math.min(1, hr.precip / maxP)).toFixed(2)})`;
        x.beginPath(); x.roundRect ? x.roundRect(px(i) - bw / 2, barBot - bh, bw, bh, 2) : x.rect(px(i) - bw / 2, barBot - bh, bw, bh); x.fill();
      }
    });
    const last = Math.max(0.0001, (hs.length - 1) * grow);
    const cs = c => `rgb(${c[0]},${c[1]},${c[2]})`;
    const g = x.createLinearGradient(0, curveBot, 0, top);
    g.addColorStop(0, cs(C.tempSolid(lo))); g.addColorStop(1, cs(C.tempSolid(hi)));
    x.strokeStyle = g; x.lineWidth = 3.5; x.lineCap = 'round'; x.lineJoin = 'round';
    x.beginPath(); x.moveTo(px(0), py(temps[0]));
    for (let i = 1; i < hs.length && i <= last + 1; i++) {
      const ax = px(i - 1), ay = py(temps[i - 1]);
      let bx = px(i), by = py(temps[i]);
      if (i > last) { const fr = last - (i - 1); bx = ax + (bx - ax) * fr; by = ay + (by - ay) * fr; }
      const mx = (ax + bx) / 2;
      x.bezierCurveTo(mx, ay, mx, by, bx, by);
    }
    x.stroke();
    x.textAlign = 'center';
    const iHi = temps.indexOf(hi), iLo = temps.indexOf(lo);
    [...new Set([iHi, iLo])].forEach(i => {
      if (i > last) return;
      x.fillStyle = cs(C.tempSolid(temps[i])); x.beginPath(); x.arc(px(i), py(temps[i]), 4.5, 0, 7); x.fill();
      x.fillStyle = INK; x.font = '600 13px ' + FONT;
      x.fillText(deg(temps[i]), px(i), i === iHi ? py(temps[i]) - 9 : py(temps[i]) + 19);
    });
    x.fillStyle = INK2; x.font = '11px ' + FONT;
    for (let i = 0; i < hs.length; i += 3) x.fillText(i === 0 ? S.now : fmtTime(hs[i].t, f.tz, { hour: 'numeric' }), px(i), h - 4);
  };
  if (!reveal || !MOVE) return paint(1);
  const step = ts => { const k = Math.min(1, (ts - t0) / 1100), e = 1 - Math.pow(1 - k, 2.5); paint(e); if (k < 1) requestAnimationFrame(step); };
  requestAnimationFrame(step);
}

// Where the sun is now between sunrise and sunset, and how much daylight is left.
function renderSun(f, now, reveal) {
  const d = f.days.find(dd => now < dd.t + 86400) || f.days[0];
  const cv = $('sunArc');
  if (!d || !d.rise || !d.set || d.set <= d.rise || !cv) { $('sunText').textContent = '—'; return; }
  const dur = sec => S.duration(Math.floor(sec / 3600), Math.floor((sec % 3600) / 60));
  $('sunText').textContent = S.daylight(dur(d.set - d.rise)) +
    (now < d.rise ? ' · ' + S.sunriseIn(dur(d.rise - now)) : now < d.set ? ' · ' + S.sunsetIn(dur(d.set - now)) : ' · ' + S.sunGone);
  const w = cv.parentElement.clientWidth - 42, h = Math.round(w / 1.618 / 1.5) + 34;
  const frac = Math.min(1, Math.max(0, (now - d.rise) / (d.set - d.rise)));
  const t0 = performance.now();
  const paint = fr => {
    const x = fitCanvas(cv, w, h);
    const base = h - 30, r = Math.min(w * 0.42, base - 10), cx = w / 2;
    // Sunrise sits at the start of reading: left in English, right in Arabic.
    const ang = v => RTL ? Math.PI * v : Math.PI * (1 - v);
    x.setLineDash([4, 5]); x.strokeStyle = INKLINE; x.lineWidth = 2;
    x.beginPath(); x.arc(cx, base, r, Math.PI, 2 * Math.PI); x.stroke();
    x.setLineDash([]); x.strokeStyle = '#ffc23d'; x.lineWidth = 3;
    x.beginPath();
    if (RTL) x.arc(cx, base, r, 2 * Math.PI - Math.PI * fr, 2 * Math.PI); else x.arc(cx, base, r, Math.PI, Math.PI + Math.PI * fr);
    x.stroke();
    x.strokeStyle = INKLINE; x.lineWidth = 1; x.beginPath(); x.moveTo(8, base); x.lineTo(w - 8, base); x.stroke();
    const a = ang(fr), sx = cx + Math.cos(a) * r, sy = base - Math.sin(a) * r;
    x.fillStyle = 'rgba(255,194,61,.33)'; x.beginPath(); x.arc(sx, sy, 13, 0, 7); x.fill();
    x.fillStyle = now >= d.rise && now <= d.set ? '#ffc23d' : '#9aa6b6'; x.beginPath(); x.arc(sx, sy, 7.5, 0, 7); x.fill();
    x.fillStyle = INK2; x.font = '12px ' + FONT;
    x.textAlign = RTL ? 'right' : 'left'; x.fillText(S.sunrise + ' ' + hhmm(d.rise, f.tz), RTL ? w - 10 : 10, h - 8);
    x.textAlign = RTL ? 'left' : 'right'; x.fillText(S.sunset + ' ' + hhmm(d.set, f.tz), RTL ? 10 : w - 10, h - 8);
  };
  if (!reveal || !MOVE) return paint(frac);
  const step = ts => { const k = Math.min(1, (ts - t0) / 1400), e = 1 - Math.pow(1 - k, 3); paint(frac * e); if (k < 1) requestAnimationFrame(step); };
  requestAnimationFrame(step);
}

// A light buzz each time the time slider passes a whole hour, where the phone allows it.
// iPhone browsers don't offer this, so there it does nothing.
let lastBuzz = -1;
// iPhone browsers can't vibrate, so the time also gives a small visible pop on each new hour.
function buzzOnHour(v) {
  const whole = Math.floor(v);
  if (whole !== lastBuzz) {
    lastBuzz = whole;
    try { navigator.vibrate && navigator.vibrate(8); } catch (e) { }
    if (MOVE) for (const el of [$('mtime'), $('seek')]) { el.classList.remove('tick'); void el.offsetWidth; el.classList.add('tick'); }
  }
}

// ---------- Colours of the page, from the sky ----------
function skyTheme(k, day, temp) {
  let bg, ink;
  if (!day) [bg, ink] = (k === 'clear' || k === 'few') ? ['#1e1b4b', '#ffffff'] : ['#22306b', '#ffffff'];
  else if (k === 'thunder') [bg, ink] = ['#ddd0f5', '#2e1f6b'];
  else if (k === 'snow' || k === 'sleet') [bg, ink] = ['#e3ecff', '#1b2a5e'];
  else if (k === 'rain' || k === 'heavy' || k === 'drizzle') [bg, ink] = ['#c9d6ff', '#1b2a5e'];
  else if (k === 'fog') [bg, ink] = ['#e1e5ea', '#2f3b4e'];
  else if (k === 'cloudy') [bg, ink] = ['#d5ddea', '#1b2a5e'];
  else if (temp >= 33) [bg, ink] = ['#ffd0b5', '#6b2a10'];
  else if (temp >= 24) [bg, ink] = ['#ffe3a3', '#5a3600'];
  else [bg, ink] = ['#cfe6ff', '#1b2a5e'];
  const r = document.documentElement.style;
  r.setProperty('--hero', bg); r.setProperty('--heroInk', ink);
}

// ---------- Icons (drawn for this app) ----------
const svg = (body, fill) => `<svg viewBox="0 0 24 24" aria-hidden="true" fill="${fill ? 'currentColor' : 'none'}" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${body}</svg>`;
const ICON = {
  pin: svg('<path d="M12 21s-6.5-6.2-6.5-11.2a6.5 6.5 0 0 1 13 0C18.5 14.8 12 21 12 21z"/><circle cx="12" cy="9.8" r="2.3"/>'),
  coat: svg('<path d="M9 3l3 2.5L15 3l4.5 2.5-1.5 4.5v11H6V10L4.5 5.5z"/><path d="M12 5.5V21M9 13h1.5M13.5 13H15"/>'),
  umbrella: svg('<path d="M3 12a9 9 0 0 1 18 0z"/><path d="M12 3v-.5M12 12v6.5a2 2 0 0 0 4 0"/>'),
  sun: svg('<rect x="3.5" y="9" width="8" height="12" rx="2"/><path d="M5.5 9V6.5h4V9M5.5 14h4"/><circle cx="17.5" cy="6.5" r="2.4"/><path d="M17.5 1.8v.8M17.5 10.4v.8M12.8 6.5h.8M21.4 6.5h.8M14.2 3.2l.6.6M20.2 9.2l.6.6M20.8 3.2l-.6.6"/>'),
  snow: svg('<path d="M12 2.5v19M3.8 7.25l16.4 9.5M3.8 16.75l16.4-9.5M9.5 4l2.5 2 2.5-2M9.5 20l2.5-2 2.5 2"/>'),
  rain: svg('<path d="M7 3.5c-3 4.6-3 7 0 7s3-2.4 0-7zM16.5 7c-3 4.6-3 7 0 7s3-2.4 0-7zM9.5 13.5c-3 4.6-3 7 0 7s3-2.4 0-7z"/>'),
  storm: svg('<path d="M13 2L5 13.5h6L10 22l8-12h-6z"/>'),
  heat: svg('<path d="M10 4.5a2 2 0 0 1 4 0v9.8a4.2 4.2 0 1 1-4 0z"/><path d="M12 9.5v7.5M17.5 4h3M17.5 8h3"/>'),
  frost: svg('<path d="M10 4.5a2 2 0 0 1 4 0v9.8a4.2 4.2 0 1 1-4 0z"/><path d="M12 15v2M18 5l3 3M21 5l-3 3"/>'),
  wind: svg('<path d="M3 8.5h11a3 3 0 1 0-3-3M3 12.5h15.5a3 3 0 1 1-3 3M3 16.5h7"/>'),
  ok: svg('<circle cx="12" cy="12" r="9"/><path d="M8 12.5l2.8 2.8L16.5 9.5"/>'),
  share: svg('<path d="M12 15V3.5M7.5 8L12 3.5 16.5 8"/><path d="M5 11.5v7.5a1.5 1.5 0 0 0 1.5 1.5h11a1.5 1.5 0 0 0 1.5-1.5v-7.5"/>'),
  expand: svg('<path d="M14 4h6v6M10 20H4v-6M20 4l-7 7M4 20l7-7"/>'),
};

// ---------- Alerts for the next three days ----------
const dayWord = (f, i) => i === 0 ? (RTL ? S.today : S.today.toLowerCase()) : i === 1 ? (RTL ? S.tomorrow : S.tomorrow.toLowerCase())
  : (RTL ? 'يوم ' : 'on ') + fmtTime(f.days[i].t, f.tz, { weekday: 'long' });
function alertsFor(f) {
  const out = [];
  f.days.slice(0, 3).forEach((d, i) => {
    const w = dayWord(f, i);
    const hrs = f.hours.filter(h => h.t >= d.t && h.t < d.t + 86400);
    const peak = hrs.length ? Math.max(...hrs.map(h => h.precip)) : 0;
    const k = kind(d.code);
    const prob = d.prob >= 10 ? d.prob : 0;
    if (d.snow >= 0.5 || (k === 'snow' && d.prob >= 30)) out.push({ red: d.snow >= 5 || d.prob >= 60, icon: 'snow', text: S.alertSnow(w, prob, d.snow >= 0.5 ? (Math.round(d.snow * 2) / 2) : 0) });
    else if (d.precip >= 15 || peak >= 6) out.push({ red: d.precip >= 25 || peak >= 10, icon: 'rain', text: S.alertRain(w, prob, r0(d.precip)) });
    if (k === 'thunder') out.push({ red: d.prob >= 60, icon: 'storm', text: S.alertStorm(w, prob) });
    if (d.max >= 40) out.push({ red: true, icon: 'heat', text: S.alertHeat(w, deg(d.max)) });
    else if (d.max >= 35) out.push({ red: false, icon: 'heat', text: S.alertHot(w, deg(d.max)) });
    if (d.min <= 0) out.push({ red: d.min <= -3, icon: 'frost', text: S.alertFrost(w, deg(d.min)) });
    if (d.gust >= 60) out.push({ red: d.gust >= 80, icon: 'wind', text: S.alertWind(w, r0(d.gust)) });
  });
  return out;
}
function renderAlerts(f) {
  const a = alertsFor(f);
  $('alerts').innerHTML = a.length
    ? a.map(x => `<div class="alert ${x.red ? 'red' : 'orange'}">${ICON[x.icon]}<span>${esc(x.text)}</span></div>`).join('')
    : `<div class="alert calm">${ICON.ok}<span>${esc(S.noAlerts)}</span></div>`;
}

// ---------- Advice: clothes, umbrella, sunscreen ----------
let adviceFull = '';
function renderAdvice(f, now) {
  const next = f.hours.filter(h => h.t + 3600 > now).slice(0, 12);
  const feels = next.map(h => h.feel).filter(v => !isNaN(v));
  const lo = feels.length ? Math.min(...feels) : f.cur.feel, hi = feels.length ? Math.max(...feels) : f.cur.feel;
  const ci = lo <= 0 ? 0 : lo <= 7 ? 1 : lo <= 13 ? 2 : hi >= 27 ? 5 : lo <= 19 ? 3 : 4;
  const snowSoon = next.some(h => kind(h.code) === 'snow');
  const clothes = S.clothes[ci] + (snowSoon ? SEP + S.snowBoots : '');
  const prob = next.length ? Math.max(...next.map(h => h.prob)) : 0;
  const sum = next.reduce((s, h) => s + h.precip, 0);
  const wet = prob >= 40 || sum >= 1;
  const uvs = next.filter(h => h.day).map(h => h.uv).filter(v => !isNaN(v));
  const uv = uvs.length ? Math.max(...uvs) : (isNaN(f.days[0].uv) ? 0 : f.days[0].uv);
  const tiles = [
    { icon: 'coat', red: lo <= 7 || hi >= 33, title: clothes, sub: S.clothesFor(deg(lo), deg(hi)) },
    { icon: 'umbrella', red: wet, title: wet ? S.umbrellaYes(prob) : S.umbrellaNo, sub: sum >= 0.1 ? sum.toFixed(1) + ' ' + S.mm : '' },
    { icon: 'sun', red: uv >= 3, title: uv >= 3 ? S.sunYes(r0(uv)) : S.sunNo, sub: '' },
  ];
  adviceFull = tiles.map(t => `<div class="tip${t.red ? ' red' : ''}"><i>${ICON[t.icon]}</i><div><b>${esc(t.title)}</b>${t.sub ? `<span>${esc(t.sub)}</span>` : ''}</div></div>`).join('');
  $('advice').innerHTML = `<div class="tipIcons">` + tiles.map(t => `<i class="${t.red ? 'red' : ''}" title="${esc(t.title)}">${ICON[t.icon]}</i>`).join('') +
    `<span class="more">${esc(LANG === 'ar' ? 'اضغط للتفاصيل' : 'Tap for details')}</span></div>`;
}

function fitCanvas(cv, w, h) {
  const dpr = window.devicePixelRatio || 1;
  cv.width = Math.round(w * dpr); cv.height = Math.round(h * dpr);
  cv.style.width = w + 'px'; cv.style.height = h + 'px';
  const x = cv.getContext('2d');
  x.setTransform(dpr, 0, 0, dpr, 0, 0);
  return x;
}
const FONT = 'Cairo, -apple-system, "SF Pro Text", "SF Arabic", Roboto, "Noto Sans Arabic", sans-serif';
// Navy ink for charts on the white cards.
const INK = '#1b2a5e', INK2 = 'rgba(27,42,94,.66)', INKLINE = 'rgba(27,42,94,.16)';

// Rain over the next two hours. Now is at the start of the line: the right in Arabic, the left in English.
function drawNext(f, now) {
  const cv = $('nextChart');
  const w = cv.parentElement.clientWidth - 42, h = 130;
  const x = fitCanvas(cv, w, h);
  const top = 8, bot = h - 22, span = 7200;
  const lvl = mm => Math.min(1, Math.sqrt(mm * 4 / 12));
  const px = t => { const fr = Math.min(span, Math.max(0, t - now)) / span; return RTL ? w - w * fr : w * fr; };
  x.strokeStyle = INKLINE; x.fillStyle = INK2; x.font = '12px ' + FONT; x.textAlign = RTL ? 'left' : 'right';
  [[S.light, 0.5], [S.moderate, 2.5], [S.heavy, 7.6]].forEach(([s, r]) => {
    const y = bot - (bot - top) * lvl(r / 4);
    x.beginPath(); x.moveTo(0, y); x.lineTo(w, y); x.stroke();
    x.fillText(s, RTL ? 2 : w - 2, y - 3);
  });
  const pts = f.quarters.filter(q => q.t + 900 > now - 900).map(q => [px(q.t + 450), bot - (bot - top) * lvl(q.precip)]);
  if (pts.length) {
    x.beginPath(); x.moveTo(RTL ? w : 0, bot);
    pts.forEach(([a, b]) => x.lineTo(a, b));
    x.lineTo(pts[pts.length - 1][0], bot); x.closePath();
    const g = x.createLinearGradient(0, top, 0, bot);
    g.addColorStop(0, 'rgba(61,107,255,.85)'); g.addColorStop(1, 'rgba(61,107,255,.18)');
    x.fillStyle = g; x.fill();
  }
  x.fillStyle = INK2; x.textAlign = 'center';
  [0, 30, 60, 90, 120].forEach(m => x.fillText(S.minLabel(m), Math.min(w - 16, Math.max(16, px(now + m * 60))), h - 4));
}

function drawHourly(f, now) {
  const cv = $('hourly');
  const hrs = f.hours.filter(h => h.t + 3600 > now).slice(0, 48);
  const col = 55, w = hrs.length * col, h = 190;
  const x = fitCanvas(cv, w, h);
  const temps = hrs.map(h => h.temp);
  const lo = Math.min(...temps), hi = Math.max(...temps) + 0.01;
  const cx = i => RTL ? w - (i + 0.5) * col : (i + 0.5) * col;
  x.textAlign = 'center';
  let lastDay = null;
  hrs.forEach((hr, i) => {
    const day = fmtTime(hr.t, f.tz, { weekday: 'long' });
    if (lastDay && day !== lastDay) {
      const edge = cx(i) + (RTL ? 1 : -1) * col / 2;
      x.strokeStyle = INKLINE; x.beginPath(); x.moveTo(edge, 0); x.lineTo(edge, h); x.stroke();
      x.fillStyle = INK2; x.font = '11px ' + FONT; x.textAlign = RTL ? 'right' : 'left'; x.fillText(day, edge + (RTL ? -3 : 3), 10); x.textAlign = 'center';
    }
    lastDay = day;
    x.fillStyle = i === 0 ? INK : INK2; x.font = (i === 0 ? '600 ' : '') + '13px ' + FONT;
    x.fillText(i === 0 ? S.now : fmtTime(hr.t, f.tz, { hour: 'numeric' }), cx(i), 28);
    drawSymbolAt(x, kind(hr.code), hr.day, cx(i), 54, 30);
  });
  const ty = t => 150 - 60 * (t - lo) / (hi - lo);
  x.lineWidth = 2.5; x.strokeStyle = 'rgba(27,42,94,.55)'; x.beginPath();
  hrs.forEach((hr, i) => i ? x.lineTo(cx(i), ty(hr.temp)) : x.moveTo(cx(i), ty(hr.temp))); x.stroke();
  hrs.forEach((hr, i) => {
    const c = C.tempSolid(hr.temp);
    x.fillStyle = `rgb(${c[0]},${c[1]},${c[2]})`; x.beginPath(); x.arc(cx(i), ty(hr.temp), 4.5, 0, 7); x.fill();
    x.fillStyle = INK; x.font = '600 15px ' + FONT; x.fillText(deg(hr.temp), cx(i), ty(hr.temp) - 9);
    if (hr.prob >= 20 || hr.precip >= 0.1) {
      x.fillStyle = '#3346a8'; x.font = '600 12px ' + FONT;
      x.fillText(hr.prob + '%', cx(i), 172);
      if (hr.precip >= 0.1) { x.fillStyle = INK2; x.font = '11px ' + FONT; x.fillText(hr.precip.toFixed(1) + ' ' + S.mm, cx(i), 186); }
    }
  });
  cv.parentElement.scrollLeft = 0;
}

function renderDays(f) {
  const lo = Math.min(...f.days.map(d => d.min)), hi = Math.max(...f.days.map(d => d.max)) + 0.01;
  const wet = f.days.slice(1, 8).filter(d => d.prob >= 50 && d.precip >= 1).map(d => fmtTime(d.t, f.tz, { weekday: 'long' }));
  const w7 = f.days.slice(0, 7);
  const rain = !wet.length ? S.noRainWeek : wet.length === 1 ? S.rainOn(wet[0]) : wet.length <= 3 ? S.rainOnDays(wet) : S.wetWeek;
  $('week').textContent = S.weekLine(rain, deg(Math.min(...w7.map(d => d.min))), deg(Math.max(...w7.map(d => d.max))));
  $('days').innerHTML = f.days.map((d, i) => {
    const a = (d.min - lo) / (hi - lo) * 100, b = (d.max - lo) / (hi - lo) * 100;
    const c1 = C.tempSolid(d.min), c2 = C.tempSolid(d.max);
    const name = i === 0 ? S.today : fmtTime(d.t, f.tz, { weekday: 'long' });
    const short = i === 0 ? S.today : fmtTime(d.t, f.tz, { weekday: 'short' });
    return `<div class="day" data-i="${i}"><span class="nm"><b class="l">${esc(name)}</b><b class="s">${esc(short)}</b></span><canvas width="68" height="68" data-k="${kind(d.code)}"></canvas>` +
      `<span class="dim mn">${deg(d.min)}</span><div class="bar"><i style="inset-inline-start:${a}%;inset-inline-end:${100 - b}%;background:linear-gradient(to ${RTL ? 'left' : 'right'},rgb(${c1.slice(0, 3)}),rgb(${c2.slice(0, 3)}))"></i></div>` +
      `<span>${deg(d.max)}</span>${d.prob >= 20 ? `<span class="rain" style="grid-column:2">${d.prob}%</span>` : ''}</div>`;
  }).join('');
  document.querySelectorAll('#days canvas').forEach(cv => drawSymbol(cv, cv.dataset.k, true));
  document.querySelectorAll('#days .day').forEach(el => el.onclick = () => {
    if (!$('top2').classList.contains('open')) return;
    const open = el.querySelector('.dayMore');
    if (open) { open.remove(); return; }
    const d = f.days[+el.dataset.i];
    const m = document.createElement('div'); m.className = 'dayMore';
    m.textContent = S.dayMore(WMO[d.code] || '', d.prob, d.precip.toFixed(1), r0(d.wind), isNaN(d.uv) ? '—' : r0(d.uv), hhmm(d.rise, f.tz), hhmm(d.set, f.tz));
    el.appendChild(m);
  });
}

// Weather symbols drawn with plain shapes.
function drawSymbol(cv, k, day, tm = -1) {
  const x = cv.getContext('2d');
  x.clearRect(0, 0, cv.width, cv.height);
  drawSymbolAt(x, k, day, cv.width / 2, cv.height / 2, cv.width * 0.9, tm);
}
// tm is seconds for the moving picture on the main screen; below 0 the picture stands still.
function drawSymbolAt(x, k, day, cx, cy, size, tm = -1) {
  const s = size / 2, live = tm >= 0;
  const sun = (a, b, r) => {
    x.fillStyle = '#ffc93c'; x.beginPath(); x.arc(a, b, r * (live ? 1 + 0.03 * Math.sin(tm * 2) : 1), 0, 7); x.fill();
    x.strokeStyle = '#ffc93c'; x.lineWidth = r * 0.22; x.lineCap = 'round';
    for (let i = 0; i < 8; i++) {
      const g = i * Math.PI / 4 + (live ? tm * 0.35 : 0);
      x.beginPath(); x.moveTo(a + Math.cos(g) * r * 1.35, b + Math.sin(g) * r * 1.35); x.lineTo(a + Math.cos(g) * r * 1.75, b + Math.sin(g) * r * 1.75); x.stroke();
    }
  };
  const moon = (a, b, r) => {
    if (live) b += Math.sin(tm * 1.1) * r * 0.06;
    x.fillStyle = '#e9e4c8'; x.beginPath(); x.arc(a, b, r, 0, 7); x.fill();
    x.globalCompositeOperation = 'destination-out'; x.beginPath(); x.arc(a + r * 0.55, b - r * 0.35, r * 0.85, 0, 7); x.fill();
    x.globalCompositeOperation = 'source-over';
  };
  const cloud = (a, b, r, col) => {
    if (live) a += Math.sin(tm * 0.7 + b * 0.01) * r * 0.07;
    x.fillStyle = col; x.beginPath();
    x.arc(a - r * 0.45, b + r * 0.1, r * 0.45, 0, 7); x.arc(a + r * 0.05, b - r * 0.2, r * 0.6, 0, 7); x.arc(a + r * 0.55, b + r * 0.12, r * 0.42, 0, 7);
    x.fill(); x.fillRect(a - r * 0.45, b + r * 0.1, r, r * 0.45);
  };
  const drops = (a, b, n) => {
    x.strokeStyle = '#5aa7ff'; x.lineWidth = s * 0.1; x.lineCap = 'round';
    for (let i = 0; i < n; i++) {
      const dx = a + (i - (n - 1) / 2) * s * 0.32;
      // Each drop falls a short way and fades, then starts again.
      const ph = live ? (tm * 1.3 + i * 0.37) % 1 : 0, dy = ph * s * 0.3, sl = ph * s * 0.05;
      x.globalAlpha = live ? 1 - ph * ph : 1;
      x.beginPath(); x.moveTo(dx + s * 0.06 - sl, b - s * 0.12 + dy); x.lineTo(dx - s * 0.06 - sl, b + s * 0.12 + dy); x.stroke();
    }
    x.globalAlpha = 1;
  };
  const flakes = (a, b) => {
    x.fillStyle = '#e4f1ff';
    for (let i = -1; i <= 1; i++) {
      const ph = live ? (tm * 0.55 + (i + 1) * 0.33) % 1 : 0;
      x.globalAlpha = live ? 1 - ph * ph : 1;
      x.beginPath(); x.arc(a + i * s * 0.32 + (live ? Math.sin(tm * 2 + i) * s * 0.05 : 0), b + (i % 2) * s * 0.08 + ph * s * 0.3, s * 0.08, 0, 7); x.fill();
    }
    x.globalAlpha = 1;
  };
  const sky = (a, b, r) => day ? sun(a, b, r) : moon(a, b, r * 1.1);
  if (k === 'clear') sky(cx, cy, s * 0.5);
  else if (k === 'few') { sky(cx - s * 0.15, cy - s * 0.15, s * 0.42); cloud(cx + s * 0.25, cy + s * 0.35, s * 0.45, '#e8edf3'); }
  else if (k === 'partly') { sky(cx - s * 0.25, cy - s * 0.3, s * 0.38); cloud(cx + s * 0.1, cy + s * 0.2, s * 0.7, '#e8edf3'); }
  else if (k === 'fog') { cloud(cx, cy - s * 0.2, s * 0.7, '#c5ccd6'); x.strokeStyle = '#c5ccd6'; x.lineWidth = s * 0.1; for (let i = 0; i < 3; i++) { const d = live ? Math.sin(tm * 0.8 + i * 1.7) * s * 0.1 : 0; x.beginPath(); x.moveTo(cx - s * 0.7 + d, cy + s * (0.45 + i * 0.2)); x.lineTo(cx + s * 0.7 + d, cy + s * (0.45 + i * 0.2)); x.stroke(); } }
  else if (k === 'drizzle' || k === 'rain' || k === 'heavy') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); drops(cx, cy + s * 0.45, k === 'drizzle' ? 2 : k === 'rain' ? 3 : 4); }
  else if (k === 'snow') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); flakes(cx, cy + s * 0.5); }
  else if (k === 'sleet') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); drops(cx - s * 0.2, cy + s * 0.45, 2); flakes(cx + s * 0.25, cy + s * 0.5); }
  else if (k === 'thunder') {
    cloud(cx, cy - s * 0.25, s * 0.75, '#9aa6b6');
    // Two quick flashes every three seconds.
    if (live) { const ph = tm % 3; x.globalAlpha = (ph < 0.1 || (ph > 0.22 && ph < 0.3)) ? 1 : 0.45; }
    x.fillStyle = '#ffd23f'; x.beginPath(); x.moveTo(cx + s * 0.05, cy); x.lineTo(cx - s * 0.2, cy + s * 0.45); x.lineTo(cx, cy + s * 0.45); x.lineTo(cx - s * 0.12, cy + s * 0.85); x.lineTo(cx + s * 0.25, cy + s * 0.3); x.lineTo(cx + s * 0.05, cy + s * 0.3); x.closePath(); x.fill();
    x.globalAlpha = 1;
  } else { cloud(cx + s * 0.25, cy - s * 0.2, s * 0.55, '#9aa6b6'); cloud(cx - s * 0.05, cy + s * 0.15, s * 0.75, '#dde3ea'); }
}

// ---------- Dialogs: places, menu, history ----------
function dialog(html, wire, sheet) {
  const d = $('dlg');
  d.classList.toggle('sheet', !!sheet);
  $('dlgBody').innerHTML = html;
  wire && wire(d);
  if (!d.open) d.showModal();
}
const closeRow = (label, extra) => `<div class="row">${extra || ''}<button class="pill" id="closeD">${esc(label || S.close)}</button></div>`;
function placesDialog() {
  dialog(`<h3>${esc(S.places)}</h3><div class="list">` + places.map((p, i) =>
    `<button data-i="${i}">${i === sel ? '✓ ' : ''}${esc(p.gps ? S.myLocationNow : pname(p))}</button>`).join('') +
    '</div>' + closeRow(S.close, `<button class="pill" id="addP">${esc(S.addPlace)}</button><button class="pill" id="delP">${esc(S.remove)}</button>`), d => {
    d.querySelectorAll('.list button').forEach(b => b.onclick = () => { sel = +b.dataset.i; store.set('sel', sel); d.close(); refresh(); });
    $('closeD').onclick = () => d.close();
    $('addP').onclick = searchDialog;
    $('delP').onclick = () => dialog(`<h3>${esc(S.removePlace)}</h3><div class="list">` + places.map((p, i) => p.gps ? '' :
      `<button data-i="${i}">✕ ${esc(pname(p))}</button>`).join('') + '</div>' + closeRow(S.done), d2 => {
      d2.querySelectorAll('.list button').forEach(b => b.onclick = () => {
        places.splice(+b.dataset.i, 1); sel = 0; store.set('places', places); store.set('sel', 0); placesDialog();
      });
      $('closeD').onclick = () => { d2.close(); refresh(); };
    });
  });
}
function searchDialog() {
  dialog(`<h3>${esc(S.addPlace)}</h3><input id="q" placeholder="${esc(S.cityName)}" autocomplete="off"><div class="list" id="res"></div>` + closeRow(S.cancel), d => {
    $('closeD').onclick = () => d.close();
    let timer = 0;
    $('q').oninput = () => {
      clearTimeout(timer);
      const q = $('q').value.trim();
      if (q.length < 2) return;
      timer = setTimeout(async () => {
        try {
          const o = await getJSON('https://geocoding-api.open-meteo.com/v1/search?name=' + encodeURIComponent(q) + '&count=15&language=' + LANG + '&format=json');
          const res = (o.results || []).map(r => ({ name: r.name, sub: [r.admin1, r.country].filter(Boolean).join(SEP), lat: r.latitude, lon: r.longitude }));
          $('res').innerHTML = res.map((r, i) => `<button data-i="${i}">${esc(r.name)} <span class="dim small">${esc(r.sub)}</span></button>`).join('') || `<p class="dim">${esc(S.noResults)}</p>`;
          $('res').querySelectorAll('button').forEach(b => b.onclick = () => {
            const r = res[+b.dataset.i];
            places.push({ name: r.name, lat: r.lat, lon: r.lon });
            sel = places.length - 1; store.set('places', places); store.set('sel', sel);
            d.close(); refresh();
          });
        } catch (e) { $('res').innerHTML = `<p class="dim">${esc(S.searchFailed)}</p>`; }
      }, 350);
    };
    setTimeout(() => $('q').focus(), 50);
  });
}
function historyDialog() {
  const list = checks.length ? checks.map((e, i) =>
    `<button data-i="${i}"><b>${esc(e.name)}</b> · ${deg(e.temp)} ${esc(WMO[e.code] || '')}<br><span class="dim small">${esc(whenLocal(e.t))} · ${esc(e.device)}<br>${coords(e.lat, e.lon)} · ${esc(e.gps ? S.gpsWord + (e.acc ? ' ±' + e.acc + ' m' : '') : S.savedPlace)}</span></button>`).join('')
    : `<p class="dim">${esc(S.historyEmpty)}</p>`;
  dialog(`<h3>${esc(S.history)}</h3><p class="dim small">${esc(S.historyNote)}</p><div class="list scroll">${list}</div>` +
    closeRow(S.close, checks.length ? `<button class="pill" id="hShare">${esc(S.share)}</button><button class="pill" id="hClear">${esc(S.clear)}</button>` : ''), d => {
    $('closeD').onclick = () => d.close();
    d.querySelectorAll('.list button').forEach(b => b.onclick = () => { d.close(); showCheck(checks[+b.dataset.i]); });
    if (!checks.length) return;
    $('hShare').onclick = async () => {
      // Only on a press of Share: the phone's own share sheet, or a copy to paste.
      const text = S.appName + ' · ' + S.history + '\n' + checks.map(checkLine).join('\n');
      try {
        if (navigator.share) await navigator.share({ title: S.history, text });
        else { await navigator.clipboard.writeText(text); $('hShare').textContent = S.copied; }
      } catch (e) { /* The share sheet was closed. */ }
    };
    $('hClear').onclick = () => { if (confirm(S.clearSure)) { checks = []; store.set('checks', checks); historyDialog(); } };
  });
}
function aboutDialog() {
  dialog(`<h3>${esc(S.about)}</h3><p>${esc(S.aboutText)}</p><p class="dim small">${esc(S.aboutNote)}</p>` + (COUNTER ? `<p class="dim small">${esc(S.aboutCount)}</p>` : '') + closeRow(), d2 => { $('closeD').onclick = () => d2.close(); });
}
// Settings: grouped white cards on the pale page, each row with a soft coloured tile.
function menuDialog() {
  const T = { green: '#d9f1e4', amber: '#ffe9c7', violet: '#e7e0ff', rose: '#ffdede', blue: '#d6e4ff', teal: '#d3f1f4' };
  const AR = LANG === 'ar', t = (a, e) => AR ? a : e;
  const ti = (icon, c) => `<span class="ti" style="background:${c}">${ICON[icon]}</span>`;
  const chev = `<span class="chev" aria-hidden="true">${RTL ? '‹' : '›'}</span>`;
  const nav = (id, icon, c, label, val) => `<button class="srow" id="${id}">${ti(icon, c)}<span class="lab">${esc(label)}</span>${val ? `<span class="val">${esc(val)}</span>` : ''}${chev}</button>`;
  const seg = (id, icon, c, label, opts, sel) => `<div class="srow">${ti(icon, c)}<span class="lab">${esc(label)}</span><div class="seg" role="group" aria-label="${esc(label)}" id="${id}">` +
    opts.map((o, i) => `<button type="button" data-i="${i}" aria-pressed="${i === sel}" dir="ltr">${esc(o)}</button>`).join('') + '</div></div>';
  const group = (name, rows) => `<section class="sgroup"><h4>${esc(name)}</h4><div class="sbox">${rows.join('')}</div></section>`;
  const place = ($('placeBtn').textContent || '').replace('▾', '').trim();
  const html = `<div class="sheetIn"><div class="shead"><button class="pill round" id="closeD" aria-label="${esc(S.close)}">${RTL ? '→' : '←'}</button><h3>${esc(t('الإعدادات', 'Settings'))}</h3></div>` +
    group(t('الوحدات', 'Units'), [seg('sUnit', 'heat', T.rose, t('الحرارة', 'Temperature'), ['°C', '°F'], FAHR ? 1 : 0)]) +
    group(t('الخريطة', 'Map'), [
      seg('sSpeed', 'wind', T.blue, t('سرعة التشغيل', 'Play speed'), SPEEDS.map(v => v + '×'), SPEEDS.indexOf(speed)),
      seg('sRes', 'expand', T.violet, t('دقة الخريطة الواسعة', 'Wide map detail'), [S.km9, S.km25], RES === '0p1' ? 0 : 1),
      seg('sStyle', 'sun', T.amber, t('شكل الخريطة', 'Map style'), [t('فاتح', 'Light'), t('داكن', 'Dark')], store.get('mapLight', true) ? 0 : 1),
      nav('sFull', 'expand', T.teal, t('الخريطة بملء الشاشة', 'Full-screen map'), ''),
    ]) +
    group(t('التنبيهات', 'Alerts'), [
      seg('sRain', 'rain', T.blue, t('تنبيه المطر قبل وصوله', 'Rain alert before it arrives'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().rain ? 1 : 0),
      seg('sPink', 'storm', T.rose, t('تنبيه المنطقة الزهرية (مطر غزير)', 'Pink band alert (heavy rain)'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().pink ? 1 : 0),
      seg('sDrop', 'heat', T.violet, t('تنبيه هبوط الحرارة غداً', 'Alert for a big drop tomorrow'), [t('إيقاف', 'Off'), ...(FAHR ? ['7°', '11°', '14°'] : ['4°', '6°', '8°'])], [0, 4, 6, 8].indexOf(pushPrefs().drop)),
      seg('sFrost', 'frost', T.blue, t('تنبيه الصقيع (الصغرى 2° أو أقل)', 'Frost alert (low of 2° or less)'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().frost ? 1 : 0),
      seg('sSnow', 'snow', T.teal, t('تنبيه الثلج', 'Snow alert'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().snow ? 1 : 0),
      seg('sWind', 'wind', T.amber, t('تنبيه الرياح القوية والغبار', 'Strong wind and dust alert'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().wind ? 1 : 0),
      seg('sFog', 'sun', T.green, t('تنبيه ضباب الصباح', 'Morning fog alert'), [t('إيقاف', 'Off'), t('تشغيل', 'On')], pushPrefs().fog ? 1 : 0),
      seg('sMorning', 'sun', T.amber, t('ملخص الصباح', 'Morning summary'), [t('إيقاف', 'Off'), '6:00', '7:00', '8:00'], [0, 6, 7, 8].indexOf(pushPrefs().morning)),
    ]) + `<p class="foot" id="pushNote"></p><div class="row"><button class="pill" id="pushTest">${esc(t('أرسل إشعار تجربة', 'Send a test notification'))}</button></div>` +
    group(t('المظهر', 'Look'), [seg('sLang', 'ok', T.violet, t('اللغة', 'Language'), ['العربية', 'English'], AR ? 0 : 1)]) +
    group(t('الأماكن والسجلّ', 'Places and history'), [
      nav('mPlaces', 'pin', T.rose, S.places, place),
      nav('mHistory', 'ok', T.green, S.history, ''),
      nav('mRefresh', 'rain', T.teal, S.refreshNow, ''),
    ]) +
    group(t('المزيد', 'More'), [nav('mAbout', 'ok', T.violet, t('حول سُحُب والمصادر', 'About Sohob and sources'), '')]) + '</div>';
  dialog(html, d => {
    $('closeD').onclick = () => d.close();
    const pick = (id, fn) => $(id).querySelectorAll('button').forEach(b => b.onclick = () => {
      $(id).querySelectorAll('button').forEach(o => o.setAttribute('aria-pressed', o === b));
      fn(+b.dataset.i);
    });
    pick('sUnit', i => { if (FAHR !== (i === 1)) { store.set('fahr', i === 1); location.reload(); } });
    pick('sSpeed', i => { speed = SPEEDS[i]; store.set('speed', speed); $('speedBtn').textContent = speedText(); });
    pick('sRes', i => setRes(i ? '0p25' : '0p1'));
    pick('sStyle', i => { store.set('mapLight', i === 0); applyTheme(); });
    pick('sLang', i => { const want = i ? 'en' : 'ar'; if (want !== LANG) { store.set('lang', want); store.set('gps', null); location.reload(); } });
    $('sFull').onclick = () => { d.close(); setFull(true); };
    $('mPlaces').onclick = placesDialog;
    $('mHistory').onclick = historyDialog;
    $('mRefresh').onclick = () => { d.close(); refresh(); };
    $('mAbout').onclick = aboutDialog;
    const note = (k) => { $('pushNote').textContent = pushNoteText(k); };
    pushState().then(note);
    const setPush = (field, value) => async () => {
      const was = pushPrefs();
      const want = { ...was, [field]: value };
      const turningOn = pushAny(want) && !pushAny(was);
      // The iPhone shows its permission question only straight from a tap, before anything else waits,
      // so it is asked first, while the tap still counts.
      const asked = (pushAny(want) && window.Notification && Notification.permission === 'default') ? Notification.requestPermission() : null;
      if (asked) await asked;
      const st = await pushState();
      if (st === 'unavailable' || st === 'home' || st === 'blocked') { note(st); return; }
      store.set('push', want);
      note('busy');
      note(await pushSync(turningOn).catch(() => 'failed'));
    };
    $('pushTest').onclick = async () => {
      if (window.Notification && Notification.permission === 'default') await Notification.requestPermission();
      const st = await pushState();
      if (st !== 'on') { note(st === 'off' ? 'needone' : st); return; }
      note('busy');
      const r = await pushSync(true).catch(() => 'failed');
      note(r === 'on' ? 'testsent' : r);
    };
    pick('sRain', i => setPush('rain', i === 1)());
    pick('sPink', i => setPush('pink', i === 1)());
    pick('sMorning', i => setPush('morning', [0, 6, 7, 8][i])());
    pick('sDrop', i => setPush('drop', [0, 4, 6, 8][i])());
    for (const [id, k] of [['sFrost', 'frost'], ['sSnow', 'snow'], ['sWind', 'wind'], ['sFog', 'fog']]) pick(id, i => setPush(k, i === 1)());
  }, true);
}

// ---------- Alerts on the iPhone: web push through the Sahab service on Cloudflare ----------
const pushPrefs = () => ({ rain: false, pink: false, morning: 0, drop: 0, frost: false, snow: false, wind: false, fog: false, ...store.get('push', {}) });
const pushAny = pr => pr.rain || pr.pink || pr.morning > 0 || pr.drop > 0 || pr.frost || pr.snow || pr.wind || pr.fog;
let pushUrlCache = null;
async function pushUrl() {
  if (pushUrlCache !== null) return pushUrlCache;
  try { const r = await fetch('push.json', { cache: 'no-cache' }); pushUrlCache = r.ok ? ((await r.json()).url || '') : ''; } catch (e) { pushUrlCache = ''; }
  return pushUrlCache;
}
const isStandalone = () => navigator.standalone === true || matchMedia('(display-mode: standalone)').matches;
const isIOS = () => /iPhone|iPad|iPod/.test(navigator.userAgent);
async function pushState() {
  if (!(await pushUrl()) || !('serviceWorker' in navigator)) return 'unavailable';
  if (isIOS() && !isStandalone()) return 'home';
  if (!('PushManager' in window) || !window.Notification) return 'unavailable';
  if (Notification.permission === 'denied') return 'blocked';
  const pr = pushPrefs();
  return pushAny(pr) ? 'on' : 'off';
}
function pushNoteText(k) {
  const AR = LANG === 'ar', t = (a, e) => AR ? a : e;
  return {
    unavailable: t('التنبيهات على هذه الصفحة لم تُفعَّل بعد.', 'Alerts on this page are not set up yet.'),
    home: t('أضف الصفحة إلى الشاشة الرئيسية، ثم افتحها من أيقونتها لتعمل التنبيهات.', 'Add this page to the Home Screen, then open it from its icon for alerts to work.'),
    blocked: t('الإشعارات ممنوعة لهذه الصفحة. اسمح بها من الإعدادات > الإشعارات > سُحُب.', 'Notifications are blocked for this page. Allow them in Settings > Notifications > Sohob.'),
    on: t('التنبيهات تعمل على هذا الهاتف.', 'Alerts are on for this phone.'),
    off: t('التنبيهات متوقفة.', 'Alerts are off.'),
    busy: t('لحظة…', 'One moment…'),
    needone: t('شغّل تنبيهاً واحداً على الأقل أولاً.', 'Turn on at least one alert first.'),
    testsent: t('أرسلت إشعار تجربة، ويفترض أن يصلك خلال ثوانٍ.', 'A test notification is on its way; it should arrive in seconds.'),
    nopermission: t('لم يظهر سؤال السماح بالإشعارات. أوقف التنبيه ثم شغّله من جديد، واضغط "السماح".', 'The notification question did not show. Turn the alert off and on again, and tap Allow.'),
    failed: t('لم أستطع تشغيل التنبيهات الآن. جرّب مرة أخرى.', 'Couldn’t turn alerts on just now. Try again.'),
    rejected: t('سُجّل هاتفك، لكن خدمة أبل رفضت إشعار التجربة. أخبرني لأصلحه.', 'Your phone is registered, but Apple refused the test notification. Let me know so I can fix it.'),
  }[k] || '';
}
const unb64u = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)), c => c.charCodeAt(0));
async function pushSync(test) {
  const pr = pushPrefs(), on = pushAny(pr);
  const url = await pushUrl();
  if (!url || !('serviceWorker' in navigator) || !('PushManager' in window)) return 'unavailable';
  const reg = await navigator.serviceWorker.ready;
  let sub = await reg.pushManager.getSubscription();
  const post = (path, body) => fetch(url + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  if (!on) {
    if (sub) { await post('/unsubscribe', { sub: sub.toJSON() }).catch(() => { }); await sub.unsubscribe().catch(() => { }); }
    store.set('pushSent', null);
    return 'off';
  }
  if (Notification.permission !== 'granted') return Notification.permission === 'denied' ? 'blocked' : 'nopermission';
  if (!sub) {
    const key = (await (await fetch(url + '/vapid')).json()).key;
    sub = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: unb64u(key) });
  }
  const p = place();
  const info = { lat: p.lat, lon: p.lon, name: pname(p), lang: LANG, tz: Intl.DateTimeFormat().resolvedOptions().timeZone, fahr: FAHR, res: RES, ...pr };
  const r = await post('/subscribe', { sub: sub.toJSON(), ...info, test: !!test });
  if (!r.ok) return 'failed';
  const res = await r.json().catch(() => ({}));
  if (test && res.sent && res.sent >= 300) return 'rejected';
  store.set('pushSent', JSON.stringify(info));
  return 'on';
}
// When the place, language or units change, the service is told, so alerts follow the place shown.
function pushFollow(p) {
  const pr = pushPrefs();
  if (!pushAny(pr) || !p) return;
  const info = { lat: p.lat, lon: p.lon, name: pname(p), lang: LANG, tz: Intl.DateTimeFormat().resolvedOptions().timeZone, fahr: FAHR, res: RES, ...pr };
  if (store.get('pushSent', null) === JSON.stringify(info)) return;
  pushSync(false).catch(() => { });
}

// ---------- Forecaster's analysis: from the push service, once a day per place ----------
let anData = null, anLang = LANG;
function drawAnalysis() {
  if (!anData) return;
  const txt = anLang === 'en' ? anData.en : anData.ar;
  $('an').className = 'an' + (anLang === 'en' ? ' en' : '');
  $('an').innerHTML = txt.split(/\n+/).filter(l => l.trim()).map(l => {
    const m = l.match(/^([^:：]{1,24})[:：]\s*(.*)$/);
    return m ? `<p><b>${esc(m[1])}</b>${esc(m[2])}</p>` : `<p>${esc(l)}</p>`;
  }).join('');
  $('anLang').textContent = anLang === 'en' ? 'العربية' : 'English';
  $('anNote').textContent = S.anNote;
  $('anCard').hidden = false;
}
async function loadAnalysis(p, tz) {
  const base = await pushUrl();
  if (!base) return;
  const day = new Intl.DateTimeFormat('en-CA', { timeZone: tz }).format(new Date());
  const key = 'an:' + f4(p.lat) + f4(p.lon);
  const kept = store.get(key, null);
  // Show the saved copy at once, then ask the service, which keeps the day's text, in case it changed.
  if (kept) { anData = kept; drawAnalysis(); }
  void day;
  try {
    const q = new URLSearchParams({ lat: p.lat, lon: p.lon, tz, name: pname(p) });
    const r = await fetch(base + '/analysis?' + q);
    const o = await r.json();
    if (o && o.ar && o.en) { anData = o; store.set(key, o); drawAnalysis(); }
  } catch (e) { }
}
$('anLang').onclick = () => { anLang = anLang === 'en' ? 'ar' : 'en'; drawAnalysis(); };

// ---------- Top boxes and tips: small at rest, in full on a tap ----------
let topTimer = 0;
function setTop(open) {
  const el = $('top2');
  clearTimeout(topTimer);
  if (open) topTimer = setTimeout(() => setTop(false), 20000);
  if (el.classList.contains('open') === open) return;
  el.classList.toggle('open', open);
  topTitle();
  if (fc) render();
}
function topTitle() { $('weekCard').querySelector('h2').textContent = $('top2').classList.contains('open') ? S.tenDays : S.week7; }
topTitle();
for (const id of ['heroCard', 'weekCard']) $(id).addEventListener('click', () => setTop(true));
$('tipsCard').onclick = () => dialog(`<h3>${esc(S.advice)}</h3><div class="advice">${adviceFull}</div>` + closeRow(), d => { $('closeD').onclick = () => d.close(); });

// ---------- Map ----------
const STEPS = 20;
let map = null, mode = store.get('mapMode', 2), playing = true, pos = 0, hold = 0, full = false;
// Play speed: 1×, 1.25×, 2× or 3×, kept between visits.
const SPEEDS = [1, 1.25, 2, 3];
let speed = SPEEDS.includes(store.get('speed', 1.25)) ? store.get('speed', 1.25) : 1.25;
const speedText = () => speed + '×';
let radar = [], radarAt = 0, sat = [], satAt = 0, grid = null, gridBusy = false, lastGridTry = 0, pin = null, pinMarker = null, placeMarker = null, checkMarker = null;
const tf = v => deg(v);
const TEMP_LEGEND = { fn: C.temp, from: -10, to: 45, ticks: [-10, 0, 10, 20, 30, 40].map(v => [v, deg(v)]) };
const RAIN_LEGEND = { fn: C.rain, from: 0.1, to: 34, ticks: [[0.6, S.light], [4, S.moderate], [16, S.heavy], [31, S.extreme]] };
const MODES = [
  { id: 'radar', kind: 'radar', legend: RAIN_LEGEND },
  { id: 'sat', kind: 'sat', legend: null },
  { id: 'precip', kind: 'grid', key: 'precip', fn: C.precip, under: ['cloud', C.cloudUnder], legend: RAIN_LEGEND },
  { id: 'temp', kind: 'grid', key: 'temp', fn: C.temp, label: tf, legend: TEMP_LEGEND },
  { id: 'feel', kind: 'grid', key: 'feel', fn: C.temp, label: tf, legend: TEMP_LEGEND },
  { id: 'wind', kind: 'grid', key: 'wind', fn: C.wind, particles: true, legend: { fn: C.wind, from: 0, to: 90, ticks: [[0, '0'], [20, '20'], [40, '40'], [60, '60'], [85, S.kmh]] } },
  { id: 'cloud', kind: 'grid', key: 'cloud', fn: C.cloud, legend: { fn: C.cloud, from: 0, to: 100, ticks: [[10, S.clearSky], [50, '50%'], [95, S.cloudy]] } },
  { id: 'aqi', kind: 'grid', key: 'aqi', fn: C.aqi, label: v => '' + r0(v), legend: { fn: C.aqi, from: 0, to: 300, ticks: [[25, S.good], [100, S.fair], [175, S.unhealthy], [280, S.hazardous]] } },
  { id: 'dust', kind: 'grid', key: 'dust', fn: C.dust, legend: { fn: C.dust, from: 20, to: 1500, ticks: [[50, S.light], [250, S.medium], [1200, S.dense]] } },
  { id: 'dew', kind: 'grid', key: 'dew', fn: C.temp, label: tf, legend: TEMP_LEGEND },
  { id: 'uv', kind: 'grid', key: 'uv', fn: C.uv, label: v => v < 0.5 ? '' : '' + r0(v), legend: { fn: C.uv, from: 0, to: 12, ticks: [[1.5, S.low], [4.5, S.medium], [7, S.high], [10, S.veryHigh]] } },
  { id: 'pres', kind: 'grid', key: 'pres', fn: C.pres, label: v => '' + r0(v), legend: { fn: C.pres, from: 985, to: 1040, ticks: [[990, S.low], [1013, '1013'], [1035, S.high]] } },
];
MODES.forEach(m => { m.name = S.modes[m.id][0]; m.note = S.modes[m.id][1] + (m.id === 'sat' ? new Date().getFullYear() + '.' : ''); });
// Web Mercator, whole world = 1.
const mercY = lat => { const r = Math.max(-85, Math.min(85, lat)) * Math.PI / 180; return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2; };
const mercLat = y => Math.atan(Math.sinh(Math.PI * (1 - 2 * y))) * 180 / Math.PI;

const VARS = { temp: 'temperature_2m', feel: 'apparent_temperature', rain: 'precipitation', wind: 'wind_speed_10m', dir: 'wind_direction_10m', cloud: 'cloud_cover', dew: 'dew_point_2m', uv: 'uv_index', pres: 'pressure_msl', snow: 'snowfall' };

// Three days back and six days ahead.
const GRID_HOURS = '&past_hours=72&forecast_hours=144';
const CHUNK = 200;
async function fetchPoints(base, la, lo) {
  const parts = [];
  for (let i = 0; i < la.length; i += CHUNK) parts.push(getJSON(base + '&latitude=' + la.slice(i, i + CHUNK) + '&longitude=' + lo.slice(i, i + CHUNK), 60000)
    .then(o => Array.isArray(o) ? o : [o]));
  return (await Promise.all(parts)).flat();
}
async function fetchGrid(lon0, lat0, lon1, lat1, nx, ny) {
  const lons = [...Array(nx)].map((_, i) => lon0 + (lon1 - lon0) * i / (nx - 1));
  const y0 = mercY(lat1), y1 = mercY(lat0);
  const ys = [...Array(ny)].map((_, j) => y0 + (y1 - y0) * j / (ny - 1));
  const lats = ys.map(mercLat);
  const la = [], lo = [];
  for (let j = 0; j < ny; j++) for (let i = 0; i < nx; i++) { la.push(lats[j].toFixed(2)); lo.push(lons[i].toFixed(2)); }
  const n = nx * ny;
  const base = 'https://api.open-meteo.com/v1/forecast?hourly=' + Object.values(VARS).join(',') + GRID_HOURS + '&timezone=GMT&timeformat=unixtime&wind_speed_unit=kmh';
  let arr, model = 'ECMWF IFS 9 km';
  // ECMWF's 9 km model first; if it is unavailable, Open-Meteo's own choice for the area.
  try { arr = await fetchPoints(base + '&models=ecmwf_ifs', la, lo); } catch (e) { arr = await fetchPoints(base, la, lo); model = ''; }
  const times = arr[0].hourly.time;
  const nt = times.length;
  const F = {};
  for (const k in VARS) F[k] = [...Array(nt)].map(() => new Float32Array(n).fill(NaN));
  arr.slice(0, n).forEach((o, k) => {
    for (const key in VARS) {
      const a = o.hourly[VARS[key]] || o.hourly[VARS[key] + '_ecmwf_ifs'];
      if (a) for (let s = 0; s < nt; s++) F[key][s][k] = a[s] == null ? NaN : a[s];
    }
  });
  F.u = [...Array(nt)].map(() => new Float32Array(n)); F.v = [...Array(nt)].map(() => new Float32Array(n));
  F.precip = [...Array(nt)].map(() => new Float32Array(n));
  for (let s = 0; s < nt; s++) for (let k = 0; k < n; k++) {
    const sp = F.wind[s][k], d = F.dir[s][k] * Math.PI / 180;
    if (!isNaN(sp) && !isNaN(d)) { F.u[s][k] = -sp * Math.sin(d); F.v[s][k] = -sp * Math.cos(d); }
    const p = isNaN(F.rain[s][k]) ? 0 : F.rain[s][k];
    const sn = isNaN(F.snow[s][k]) ? 0 : F.snow[s][k] * 10 / 7; // 7 cm of snow is about 10 mm of water
    F.precip[s][k] = (sn > 0.05 && sn >= p * 0.5) ? -Math.max(p, sn) : p;
  }
  return { nx, ny, lons, lats, ys, times, F, la, lo, model, fetched: Date.now() };
}
// ---------- The wide map: Egypt to Iraq, Turkey to Saudi Arabia, built every three hours from ECMWF open data ----------
const REGION = { lon0: 24, lon1: 50, lat0: 14, lat1: 42 };
const REGION_KEYS = new Set(['precip', 'cloud', 'temp', 'feel', 'wind', 'dew', 'pres']);
let RES = store.get('res', '0p1') === '0p25' ? '0p25' : '0p1';
const resText = () => RES === '0p1' ? S.km9 : S.km25;
let reg = null, regBusy = null, dyn = null;
const inRegion = (lon, lat) => lon >= REGION.lon0 && lon <= REGION.lon1 && lat >= REGION.lat0 && lat <= REGION.lat1;
function regionView() {
  const md = MODES[mode];
  if (md.kind !== 'grid' || !REGION_KEYS.has(md.key)) return false;
  const v = visible(), c = map.getCenter();
  return inRegion(c.lng, c.lat) && v[2] - v[0] < 70;
}
async function loadRegion() {
  if (reg && reg.res === RES && Date.now() - reg.checked < 20 * 60000) return reg;
  if (regBusy) return regBusy;
  regBusy = (async () => {
    const meta = await getJSON('data/' + RES + '/meta.json?' + Math.floor(Date.now() / 600000), 30000);
    if (reg && reg.res === RES && reg.meta.run === meta.run && reg.meta.built === meta.built) { reg.checked = Date.now(); return reg; }
    const nx = meta.nx, ny = meta.ny, y0 = mercY(meta.lat0), y1 = mercY(meta.lat1);
    const lons = [...Array(nx)].map((_, i) => meta.lon0 + (meta.lon1 - meta.lon0) * i / (nx - 1));
    const ys = [...Array(ny)].map((_, j) => y0 + (y1 - y0) * j / (ny - 1));
    reg = { region: true, res: RES, meta, nx, ny, lons, ys, lats: ys.map(mercLat), times: meta.times, F: {}, L: {}, model: 'ECMWF', fetched: Date.now(), checked: Date.now(), busy: {} };
    return reg;
  })();
  try { return await regBusy; } finally { regBusy = null; }
}
// One grey picture holds every frame of a field; each pixel is one value.
async function regField(g, key) {
  if (g.F[key]) return;
  if (key === 'wind') {
    await Promise.all([regField(g, 'u'), regField(g, 'v')]);
    // Speed from the two parts, kept as one byte a point (0.6 km/h steps), like the other fields.
    const lu = g.L.u, lv = g.L.v, lw = new Float32Array(256); for (let b = 0; b < 256; b++) lw[b] = b * 0.6;
    g.F.wind = g.F.u.map((u, s) => { const v = g.F.v[s], o = new Uint8Array(u.length); for (let k = 0; k < u.length; k++) o[k] = Math.min(255, Math.round(Math.hypot(lu[u[k]], lv[v[k]]) / 0.6)); return o; });
    g.L.wind = lw;
    return;
  }
  if (g.busy[key]) return g.busy[key];
  g.busy[key] = (async () => {
    const m = g.meta, img = new Image();
    img.crossOrigin = 'anonymous';
    img.src = 'data/' + g.res + '/' + m.files[key] + '?' + encodeURIComponent(m.built);
    await img.decode();
    const cv = document.createElement('canvas'); cv.width = img.naturalWidth; cv.height = img.naturalHeight;
    const cx = cv.getContext('2d', { willReadFrequently: true }); cx.drawImage(img, 0, 0);
    const px = cx.getImageData(0, 0, cv.width, cv.height).data, W = cv.width;
    const c = m.codes[key], n = g.nx * g.ny;
    const dec = c.kind === 'precip'
      ? b => b === 0 ? 0 : b < 128 ? ((b - 1) / 126) ** 2 * c.top : -(((b - 128) / 127) ** 2) * c.top
      : b => (b - c.add) * c.mul;
    const lut = new Float32Array(256); for (let b = 0; b < 256; b++) lut[b] = dec(b);
    // Kept as bytes (one a point) and turned into values only for the moment shown, to save memory.
    g.F[key] = g.times.map((_, s) => {
      const r = Math.floor(s / m.cols), col = s % m.cols, o = new Uint8Array(n);
      for (let j = 0; j < g.ny; j++) { const row = ((r * g.ny + j) * W + col * g.nx) * 4; for (let i = 0; i < g.nx; i++) o[j * g.nx + i] = px[row + i * 4]; }
      return o;
    });
    g.L[key] = lut;
  })();
  try { await g.busy[key]; } finally { delete g.busy[key]; }
}
const regNeeds = md => [md.key, ...(md.under ? [md.under[0]] : []), ...(md.particles ? ['u', 'v'] : [])];

// Air quality is a separate download, made only when an air layer or a tapped point needs it.
async function addAir(g) {
  if (!g || g.region || g.F.aqi || g.airBusy) return;
  g.airBusy = true;
  try {
    const aq = await fetchPoints('https://air-quality-api.open-meteo.com/v1/air-quality?hourly=us_aqi,dust' + GRID_HOURS.replace('144', '120') + '&timezone=GMT&timeformat=unixtime', g.la, g.lo);
    const n = g.nx * g.ny, nt = g.times.length;
    const aqi = [...Array(nt)].map(() => new Float32Array(n).fill(NaN)), dust = [...Array(nt)].map(() => new Float32Array(n).fill(NaN));
    const idx = new Map(g.times.map((t, i) => [t, i]));
    aq.slice(0, n).forEach((o, k) => o.hourly.time.forEach((t, s) => {
      const i = idx.get(t); if (i == null) return;
      if (o.hourly.us_aqi && o.hourly.us_aqi[s] != null) aqi[i][k] = o.hourly.us_aqi[s];
      if (o.hourly.dust && o.hourly.dust[s] != null) dust[i][k] = o.hourly.dust[s];
    }));
    g.F.aqi = aqi; g.F.dust = dust;
  } catch (e) { /* The other layers still work. */ }
  g.airBusy = false;
  if (g === grid) { field && field.redraw(); if (pin && !$('info').hidden) pointInfo(pin.lat, pin.lng); }
}
const needsAir = () => ['aqi', 'dust'].includes(MODES[mode].key);

function gFrame(g, key, p) {
  const f = g.F[key]; if (!f) return null;
  const a = Math.max(0, Math.min(g.times.length - 1, Math.floor(p))), b = Math.min(a + 1, g.times.length - 1), t = Math.max(0, Math.min(1, p - a));
  const out = new Float32Array(g.nx * g.ny), lut = g.L && g.L[key];
  if (lut) { const fa = f[a], fb = f[b]; for (let k = 0; k < out.length; k++) { const va = lut[fa[k]]; out[k] = va + (lut[fb[k]] - va) * t; } }
  else for (let k = 0; k < out.length; k++) out[k] = f[a][k] + (f[b][k] - f[a][k]) * t;
  return out;
}
function gSample(g, v, fx, fy) {
  const i = Math.min(Math.floor(fx), g.nx - 2), j = Math.min(Math.floor(fy), g.ny - 2), tx = fx - i, ty = fy - j;
  const a = v[j * g.nx + i], b = v[j * g.nx + i + 1], c = v[(j + 1) * g.nx + i], d = v[(j + 1) * g.nx + i + 1];
  return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty;
}
function gCell(g, lat, lon) {
  const fx = (lon - g.lons[0]) / (g.lons[g.nx - 1] - g.lons[0]) * (g.nx - 1);
  const fy = (mercY(lat) - g.ys[0]) / (g.ys[g.ny - 1] - g.ys[0]) * (g.ny - 1);
  return (fx < 0 || fy < 0 || fx > g.nx - 1 || fy > g.ny - 1) ? null : [fx, fy];
}
function gAt(g, key, p, lat, lon) {
  const c = gCell(g, lat, lon), v = gFrame(g, key, p);
  return (c && v) ? gSample(g, v, c[0], c[1]) : NaN;
}

// A canvas over the map for forecast fields and moving wind lines.
const Field = L.Layer.extend({
  onAdd(m) {
    this.cv = L.DomUtil.create('canvas', 'leaflet-zoom-hide');
    this.trail = L.DomUtil.create('canvas', 'leaflet-zoom-hide');
    for (const c of [this.cv, this.trail]) { c.style.position = 'absolute'; c.style.pointerEvents = 'none'; m.getPane('field').appendChild(c); }
    this.off = document.createElement('canvas');
    m.on('move zoom resize', this.redraw, this);
    m.on('movestart zoomstart', this.clearTrail, this);
    this.redraw();
  },
  onRemove(m) { this.cv.remove(); this.trail.remove(); m.off('move zoom resize', this.redraw, this); m.off('movestart zoomstart', this.clearTrail, this); },
  clearTrail() { this.parts = null; const x = this.trail.getContext('2d'); x.clearRect(0, 0, this.trail.width, this.trail.height); },
  redraw() {
    const m = this._map; if (!m) return;
    const size = m.getSize(), dpr = window.devicePixelRatio || 1;
    for (const c of [this.cv, this.trail]) {
      if (c.width !== Math.round(size.x * dpr) || c.height !== Math.round(size.y * dpr)) {
        c.width = Math.round(size.x * dpr); c.height = Math.round(size.y * dpr);
        c.style.width = size.x + 'px'; c.style.height = size.y + 'px';
        if (c === this.trail) this.parts = null;
      }
      L.DomUtil.setPosition(c, m.containerPointToLayerPoint([0, 0]));
    }
    const x = this.cv.getContext('2d');
    x.setTransform(dpr, 0, 0, dpr, 0, 0);
    x.clearRect(0, 0, size.x, size.y);
    const md = MODES[mode];
    if (!grid || md.kind !== 'grid') return;
    if (md.under) this.paint(x, md.under[0], md.under[1]);
    this.paint(x, md.key, md.fn, md.label);
  },
  paint(x, key, fn, label) {
    const g = grid, v = gFrame(g, key, pos); if (!v) return;
    const sc = Math.max(1, Math.round(170 / (g.nx - 1))), bw = (g.nx - 1) * sc + 1, bh = (g.ny - 1) * sc + 1;
    const o = this.off; if (o.width !== bw || o.height !== bh) { o.width = bw; o.height = bh; }
    const ox = o.getContext('2d'), img = ox.createImageData(bw, bh), d = img.data;
    for (let y = 0; y < bh; y++) for (let xx = 0; xx < bw; xx++) {
      const c = fn(gSample(g, v, xx / sc, y / sc));
      if (!c) continue;
      const i = (y * bw + xx) * 4; d[i] = c[0]; d[i + 1] = c[1]; d[i + 2] = c[2]; d[i + 3] = c[3];
    }
    ox.putImageData(img, 0, 0);
    const m = this._map;
    const a = m.latLngToContainerPoint([g.lats[0], g.lons[0]]), b = m.latLngToContainerPoint([g.lats[g.ny - 1], g.lons[g.nx - 1]]);
    x.imageSmoothingEnabled = true; x.imageSmoothingQuality = 'high';
    x.drawImage(o, a.x, a.y, b.x - a.x, b.y - a.y);
    if (!label) return;
    x.font = 'bold 13px sans-serif'; x.textAlign = 'center';
    const sx = Math.max(1, Math.ceil(48 / (Math.abs(b.x - a.x) / (g.nx - 1)))), sy = Math.max(1, Math.ceil(36 / (Math.abs(b.y - a.y) / (g.ny - 1))));
    for (let j = 1; j < g.ny - 1; j += sy) for (let i = 1; i < g.nx - 1; i += sx) {
      const t = v[j * g.nx + i]; if (isNaN(t)) continue;
      const p = m.latLngToContainerPoint([g.lats[j], g.lons[i]]);
      if (p.x < -20 || p.y < -20 || p.x > x.canvas.width || p.y > x.canvas.height) continue;
      const s = label(t); if (!s) continue;
      x.fillStyle = 'rgba(0,0,0,.8)'; x.fillText(s, p.x + 1, p.y + 5);
      x.fillStyle = '#fff'; x.fillText(s, p.x, p.y + 4);
    }
  },
  // Wind: lines drift with the wind and fade, drawn every frame.
  step() {
    const m = this._map, md = MODES[mode];
    if (!m || !grid || !md.particles) return;
    const size = m.getSize(), dpr = window.devicePixelRatio || 1;
    const x = this.trail.getContext('2d');
    x.setTransform(dpr, 0, 0, dpr, 0, 0);
    const count = Math.max(200, Math.min(1500, Math.round(size.x * size.y / 480)));
    if (!this.parts || this.parts.length !== count) {
      this.parts = [...Array(count)].map(() => this.spawn(size));
      x.clearRect(0, 0, size.x, size.y);
    }
    x.globalCompositeOperation = 'destination-in'; x.fillStyle = 'rgba(0,0,0,.9)'; x.fillRect(0, 0, size.x, size.y);
    x.globalCompositeOperation = 'source-over';
    x.strokeStyle = C.light ? 'rgba(28,42,68,.85)' : 'rgba(255,255,255,.85)'; x.lineWidth = 1.4; x.beginPath();
    const u = gFrame(grid, 'u', pos), v = gFrame(grid, 'v', pos), k = 0.035;
    for (const p of this.parts) {
      p.age++;
      const ll = m.containerPointToLatLng([p.x, p.y]);
      const c = gCell(grid, ll.lat, ll.lng);
      if (!c || p.age > 110) { Object.assign(p, this.spawn(size)); continue; }
      const du = gSample(grid, u, c[0], c[1]), dv = gSample(grid, v, c[0], c[1]);
      if (isNaN(du) || isNaN(dv)) { Object.assign(p, this.spawn(size)); continue; }
      const nx = p.x + du * k, ny = p.y - dv * k;
      x.moveTo(p.x, p.y); x.lineTo(nx, ny);
      p.x = nx; p.y = ny;
      if (nx < -20 || ny < -20 || nx > size.x + 20 || ny > size.y + 20) Object.assign(p, this.spawn(size));
    }
    x.stroke();
  },
  spawn(size) { return { x: Math.random() * size.x, y: Math.random() * size.y, age: Math.floor(Math.random() * 80) }; },
});
let field = null;

const HALF = 20037508.342789244;
function satTimes(xml) {
  const m = /<Dimension[^>]*name="time"[^>]*>([^<]*)<\/Dimension>/.exec(xml);
  if (!m) return [];
  const out = [];
  for (const part of m[1].trim().split(',')) {
    const b = part.trim().split('/');
    if (b.length === 3) {
      const a = Date.parse(b[0]) / 1000, e = Date.parse(b[1]) / 1000;
      const mm = /PT(?:(\d+)H)?(?:(\d+)M)?/.exec(b[2]);
      const st = mm ? (+(mm[1] || 0)) * 3600 + (+(mm[2] || 0)) * 60 : 900;
      if (!st || isNaN(a) || isNaN(e)) continue;
      let t = Math.max(a, e - 13 * 3600); t = a + Math.ceil((t - a) / st) * st;
      for (; t <= e; t += st) out.push(t);
    } else { const t = Date.parse(b[0]) / 1000; if (!isNaN(t)) out.push(t); }
  }
  return [...new Set(out)].sort((p, q) => p - q);
}
const isoZ = t => new Date(t * 1000).toISOString();

async function loadRadar() {
  if (radar.length && Date.now() - radarAt < 5 * 60000) return afterFrames();
  $('mtime').textContent = S.loadingRadar;
  try {
    const o = await getJSON('https://api.rainviewer.com/public/weather-maps.json');
    radar.forEach(f => map.removeLayer(f.layer));
    radar = o.radar.past.map(f => ({
      time: f.time,
      layer: L.tileLayer(o.host + f.path + '/512/{z}/{x}/{y}/2/1_1.png', { pane: 'radar', tileSize: 256, maxNativeZoom: 7, maxZoom: 14, opacity: 0, crossOrigin: false }),
    }));
    radarAt = Date.now();
    if (MODES[mode].kind === 'radar') afterFrames();
  } catch (e) { if (MODES[mode].kind === 'radar') $('mtime').textContent = S.radarFailed; }
}

// The last 12 hours of satellite pictures, one every half hour, ending with the newest.
const SAT_FRAMES = 25;
const halfHourly = list => list.slice(-(SAT_FRAMES * 2 - 1)).filter((_, i, a) => (a.length - 1 - i) % 2 === 0);

async function loadSat() {
  if (sat.length && Date.now() - satAt < 10 * 60000) return afterFrames();
  $('mtime').textContent = S.loadingSat;
  let ws = 'msg_iodc', times = [];
  // The Indian Ocean satellite sits closer to Jordan; the 0° one is the fallback.
  for (const w of ['msg_iodc', 'msg_fes']) {
    try {
      const r = await fetch(`https://view.eumetsat.int/geoserver/${w}/ir108/ows?service=WMS&version=1.3.0&request=GetCapabilities`);
      times = halfHourly(satTimes(await r.text()));
      if (times.length) { ws = w; break; }
    } catch (e) { /* The service may not allow this page to read its list; guess the times below. */ }
  }
  if (!times.length) {
    // Pictures come every 15 minutes and appear about half an hour later.
    const last = Math.floor((Date.now() / 1000 - 40 * 60) / 900) * 900;
    times = [...Array(SAT_FRAMES)].map((_, i) => last - (SAT_FRAMES - 1 - i) * 1800);
  }
  sat.forEach(f => map.removeLayer(f.layer));
  sat = times.map(t => ({
    time: t,
    layer: L.tileLayer.wms(`https://view.eumetsat.int/geoserver/${ws}/ir108/ows`, {
      layers: ws + ':ir108', format: 'image/jpeg', version: '1.3.0', time: isoZ(t), pane: 'sat', opacity: 0, maxNativeZoom: 8, maxZoom: 14,
    }),
  }));
  satAt = Date.now();
  if (MODES[mode].kind === 'sat') afterFrames();
}

const frames = () => MODES[mode].kind === 'radar' ? radar : MODES[mode].kind === 'sat' ? sat : [];
function afterFrames() {
  const f = frames(); if (!f.length) return;
  f.forEach(fr => { if (!map.hasLayer(fr.layer)) fr.layer.addTo(map); });
  $('seek').max = (f.length - 1) * STEPS;
  pos = 0; drawTicks(); show();
}

function visible() {
  const b = map.getBounds();
  return [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()];
}
async function ensureGrid(force, then) {
  if (regionView()) {
    if (MODES[mode].kind === 'grid' && !(grid && grid.region && grid.res === RES)) $('mtime').textContent = S.loadingGrid;
    try {
      const g = await loadRegion();
      await Promise.all(regNeeds(MODES[mode]).map(k => regField(g, k)));
      if (grid !== g) { grid = g; pos = 0; field && field.clearTrail(); }
      $('resBtn').hidden = false;
      if (MODES[mode].kind === 'grid') afterGrid();
      then && then();
      return;
    } catch (e) { /* The wide map isn't ready; the forecast for the view below still works. */ }
  }
  $('resBtn').hidden = true;
  if (grid && grid.region) { grid = dyn; pos = 0; field && field.clearTrail(); }
  const v = visible(), span = v[2] - v[0];
  const g = grid;
  const fresh = g && Date.now() - g.fetched < 90 * 60000;
  const fits = g && v[0] >= g.lons[0] && v[2] <= g.lons[g.nx - 1] && v[1] >= g.lats[g.ny - 1] && v[3] <= g.lats[0] && (g.lons[g.nx - 1] - g.lons[0]) < span * 3.5;
  if (!force && fresh && fits) { if (needsAir()) addAir(g); afterGrid(); then && then(); return; }
  if (gridBusy || Date.now() - lastGridTry < 4000) return;
  if (span > 300) { if (MODES[mode].kind === 'grid') $('mtime').textContent = S.zoomIn; return; }
  gridBusy = true; lastGridTry = Date.now();
  if (MODES[mode].kind === 'grid') $('mtime').textContent = S.loadingGrid;
  const mx = span * 0.25, my = (v[3] - v[1]) * 0.25;
  const lon0 = v[0] - mx, lon1 = v[2] + mx, lat0 = Math.max(-80, v[1] - my), lat1 = Math.min(80, v[3] + my);
  const aspect = Math.abs(mercY(lat0) - mercY(lat1)) / Math.abs((lon1 - lon0) / 360);
  const nx = 18, ny = Math.max(8, Math.min(28, Math.floor(nx * aspect)));
  let res = null;
  try { res = await fetchGrid(lon0, lat0, lon1, lat1, nx, ny); } catch (e) { }
  gridBusy = false;
  if (res) { dyn = grid = res; pos = 0; field && field.clearTrail(); if (needsAir()) addAir(res); }
  if (MODES[mode].kind === 'grid') { if (!res) $('mtime').textContent = S.gridFailed; else afterGrid(); }
  if (res && then) then();
}
const gStep = g => (g && g.times.length > 1) ? g.times[1] - g.times[0] : 3600;
function nowPos(g) {
  const now = Date.now() / 1000;
  let i = 0; for (let k = 0; k < g.times.length; k++) if (g.times[k] <= now) i = k;
  const fr = i + 1 < g.times.length ? (now - g.times[i]) / (g.times[i + 1] - g.times[i]) : 0;
  return i + Math.max(0, Math.min(1, fr));
}
function afterGrid() {
  if (!grid) return;
  $('seek').max = (grid.times.length - 1) * STEPS;
  if (pos === 0) pos = nowPos(grid);
  $('mnote').textContent = MODES[mode].note + (grid.region ? S.ecmwf(grid.meta.km) : (grid.model ? S.model : '') + S.via) + ' © OpenStreetMap contributors';
  drawTicks();
  show();
}
// Day marks under the time slider, with the present moment in orange. Time runs from the start side.
function drawTicks() {
  const cv = $('ticks'), w = cv.clientWidth; if (!w) return;
  const x = fitCanvas(cv, w, 22);
  const md = MODES[mode], inset = 12, span = w - 2 * inset;
  let times, step;
  if (md.kind === 'grid') { if (!grid) return; times = grid.times; step = 3600; }
  else { const f = frames(); if (f.length < 2) return; times = f.map(fr => fr.time); step = 0; }
  const t0 = times[0], t1 = times[times.length - 1];
  const px = t => { const d = span * (t - t0) / (t1 - t0); return RTL ? w - inset - d : inset + d; };
  x.font = '11px ' + FONT; x.textAlign = 'center'; x.fillStyle = '#a6b1c2'; x.strokeStyle = 'rgba(166,177,194,.6)'; x.lineWidth = 1;
  if (step) {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    let last = '';
    for (let t = t0; t <= t1; t += 3600) {
      const h = +new Intl.DateTimeFormat('en-GB', { timeZone: tz, hour: 'numeric', hourCycle: 'h23' }).format(new Date(t * 1000));
      if (h !== 0) continue;
      x.beginPath(); x.moveTo(px(t), 0); x.lineTo(px(t), 6); x.stroke();
      const name = fmtTime(t + 43200, tz, { weekday: 'short' });
      if (name !== last && t + 43200 <= t1) x.fillText(name, px(t + 43200), 18);
      last = name;
    }
  } else {
    for (const t of times) if (t % 1800 === 0) { x.beginPath(); x.moveTo(px(t), 0); x.lineTo(px(t), 5); x.stroke(); }
  }
  const now = Date.now() / 1000;
  if (now >= t0 && now <= t1 + 600) {
    x.strokeStyle = '#ff9f43'; x.lineWidth = 2; x.beginPath(); x.moveTo(px(Math.min(now, t1)), 0); x.lineTo(px(Math.min(now, t1)), 9); x.stroke();
  }
}

function show() {
  const md = MODES[mode];
  if (md.kind === 'grid') {
    if (!grid) return;
    pos = Math.max(0, Math.min(grid.times.length - 1, pos));
    const i = Math.floor(pos), t = grid.times[i] + (pos - i) * gStep(grid);
    $('mtime').textContent = fmtTime(Math.floor(t / 600) * 600, null, { weekday: 'long', hour: 'numeric', minute: '2-digit' });
    field && field.redraw();
  } else {
    const f = frames(); if (!f.length) return;
    pos = Math.max(0, Math.min(f.length - 1, pos));
    const i = Math.floor(pos), j = Math.min(i + 1, f.length - 1), b = pos - i;
    const top = md.kind === 'sat' ? 1 : 0.85;
    // The current picture fades into the next one, so the loop plays like a video.
    f.forEach((fr, k) => fr.layer.setOpacity(k === i ? top * (j === i ? 1 : 1 - b) : k === j ? top * b : 0));
    const t = f[i].time + (f[j].time - f[i].time) * b;
    $('mtime').textContent = fmtTime(t, null, { weekday: 'long', hour: 'numeric', minute: '2-digit' }) + ' · ' + ago(Date.now() / 1000 - t);
  }
  $('seek').value = Math.round(pos * STEPS);
  if (pin && !$('info').hidden) pointInfo(pin.lat, pin.lng);
}

function setRes(r) {
  if (r === RES) return;
  RES = r; store.set('res', r); $('resBtn').textContent = resText();
  if (grid && grid.region) grid = null;
  reg = null; ensureGrid(true);
}

function setPlaying(p) { playing = p; $('playBtn').textContent = p ? '❚❚' : '▶'; }

let lastTick = 0;
function tick(ts) {
  requestAnimationFrame(tick);
  if (document.hidden || !map) return;
  const md = MODES[mode];
  if (md.particles && field) field.step();
  if (!playing || ts - lastTick < 33) return;
  lastTick = ts;
  const last = md.kind === 'grid' ? (grid ? grid.times.length - 1 : 0) : frames().length - 1;
  if (last <= 0) return;
  if (hold > 0) { if (--hold === 0) { pos = md.kind === 'grid' ? nowPos(grid) : 0; show(); } return; }
  // At 1×, pictures: one every 0.7 s; forecast: one hour every 0.26 s. The speed button multiplies this.
  // A forecast frame three hours long plays three times as long, so time always moves at the same pace.
  pos += (md.kind === 'grid' ? 1 / 8 * 3600 / gStep(grid) : 1 / 21) * speed;
  if (pos >= last) { pos = last; hold = 45; }
  show();
}

function drawLegend() {
  const md = MODES[mode], cv = $('legend'), lg = md.legend;
  const w = cv.clientWidth; if (!w) return;
  const x = fitCanvas(cv, w, 10);
  const tx = $('legendText');
  const side = RTL ? 'right' : 'left', shift = RTL ? '50%' : '-50%';
  if (!lg) {
    x.fillStyle = C.light ? '#465469' : '#f0f4fa'; x.fillRect(0, 0, w, 10);
    tx.innerHTML = `<span style="${side}:50%;transform:translateX(${shift})">${esc(S.realClouds)}</span>`; return;
  }
  const n = 60;
  for (let i = 0; i < n; i++) {
    const v = lg.from + (lg.to - lg.from) * (i + 0.5) / n, c = lg.fn(v);
    x.fillStyle = c ? `rgb(${c[0]},${c[1]},${c[2]})` : 'rgba(255,255,255,.13)';
    x.fillRect(RTL ? w - (i + 1) * w / n : i * w / n, 0, w / n + 0.5, 10);
  }
  tx.innerHTML = lg.ticks.map(([v, s]) => {
    const r = Math.max(6, Math.min(94, (v - lg.from) / (lg.to - lg.from) * 100));
    return `<span style="${side}:${r}%;transform:translateX(${shift})">${esc(s)}</span>`;
  }).join('');
}

function setMode(m) {
  mode = m; store.set('mapMode', m);
  document.querySelectorAll('#tabs button').forEach((b, i) => b.classList.toggle('on', i === m));
  const on = document.querySelector('#tabs button.on'); on && on.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  const md = MODES[m];
  [...radar, ...sat].forEach(f => f.layer.setOpacity(0));
  if (md.kind !== 'radar') radar.forEach(f => map.removeLayer(f.layer));
  if (md.kind !== 'sat') sat.forEach(f => map.removeLayer(f.layer));
  field.clearTrail();
  $('mnote').textContent = md.note + (md.kind === 'grid' ? S.via : '') + ' © OpenStreetMap contributors';
  drawLegend();
  pos = 0;
  if (md.kind === 'radar') loadRadar(); else if (md.kind === 'sat') loadSat(); else ensureGrid(false);
  setPlaying(true);
  field.redraw();
}

function pointInfo(lat, lon) {
  const info = $('info'); info.hidden = false;
  const g = grid;
  if (g) addAir(g);
  if (g && g.region && ['temp', 'feel', 'precip', 'u', 'v', 'cloud', 'dew', 'pres'].some(k => !g.F[k])) {
    info.textContent = S.pointLoading;
    Promise.all(['temp', 'feel', 'precip', 'u', 'v', 'cloud', 'dew', 'pres'].map(k => regField(g, k))).then(() => pin && pointInfo(pin.lat, pin.lng)).catch(() => { });
    return;
  }
  if (!g || isNaN(gAt(g, 'temp', 0, lat, lon))) {
    info.textContent = S.pointLoading;
    ensureGrid(false, () => pin && pointInfo(pin.lat, pin.lng));
    return;
  }
  const p = MODES[mode].kind === 'grid' ? pos : nowPos(g);
  const v = k => gAt(g, k, p, lat, lon);
  const i = Math.floor(p), t = g.times[i] + (p - i) * gStep(g);
  const pr = v('precip'), u = v('u'), w = v('v');
  const dir = (Math.atan2(-u, -w) * 180 / Math.PI + 360) % 360;
  let s = S.point(fmtTime(t, null, { weekday: 'long', hour: 'numeric', minute: '2-digit' })) + '\n';
  s += S.pointTemp(deg(v('temp')), deg(v('feel'))) + '\n';
  s += pr <= -0.1 ? S.pointSnow((-pr).toFixed(1)) : pr >= 0.1 ? S.pointRain(pr.toFixed(1)) : S.pointDry;
  s += S.pointWind(windDir(dir), r0(Math.hypot(u, w))) + '\n';
  s += S.pointMore(r0(v('cloud')), deg(v('dew')), r0(v('pres')));
  const aqi = v('aqi'); if (!isNaN(aqi)) s += S.pointAqi(r0(aqi));
  info.textContent = s + '\n' + S.tapClose;
}

function applyTheme() {
  const light = store.get('mapLight', true);
  C.light = light;
  const mv = $('mapView');
  mv.classList.toggle('light', light); mv.classList.toggle('dark', !light);
  field && field.redraw();
  drawLegend();
}

// The map sits on the home screen under the current weather. A tap enlarges it to the whole screen.
const HANDLERS = ['dragging', 'touchZoom', 'scrollWheelZoom', 'doubleClickZoom', 'boxZoom', 'keyboard'];
function setFull(on, fromHistory) {
  if (!map || on === full) return;
  full = on;
  const mv = $('mapView');
  mv.classList.toggle('full', on); mv.classList.toggle('inline', !on);
  document.body.classList.toggle('noscroll', on);
  HANDLERS.forEach(h => map[h] && (on ? map[h].enable() : map[h].disable()));
  if (on && !fromHistory) history.pushState({ map: 1 }, '', '#map');
  if (!on) {
    $('info').hidden = true; pin = null;
    if (pinMarker) { map.removeLayer(pinMarker); pinMarker = null; }
    if (!fromHistory && location.hash === '#map') history.back();
  }
  setTimeout(() => { map.invalidateSize(); field && field.redraw(); drawLegend(); drawTicks(); }, 40);
}

function placeMarkerAt(p) {
  if (!map) return;
  if (placeMarker) placeMarker.setLatLng([p.lat, p.lon]);
  else placeMarker = L.circleMarker([p.lat, p.lon], { radius: 7, color: '#fff', weight: 3, fillColor: '#ff3b30', fillOpacity: 1 }).addTo(map);
  if (!full) map.setView([p.lat, p.lon], map.getZoom() || 7, { animate: false });
}

// One line of the check log, shown on the map.
function showCheck(e) {
  setFull(true);
  map.setView([e.lat, e.lon], 9);
  if (checkMarker) map.removeLayer(checkMarker);
  checkMarker = L.circleMarker([e.lat, e.lon], { radius: 9, color: '#fff', weight: 3, fillColor: '#ff9f0a', fillOpacity: 1 }).addTo(map)
    .bindTooltip(e.name + ' · ' + whenLocal(e.t), { permanent: true, direction: 'top', offset: [0, -10] });
}

function initMap() {
  const p = place();
  map = L.map('map', { zoomControl: false, attributionControl: false, zoomSnap: 0.25, maxZoom: 14, minZoom: 2, worldCopyJump: true });
  map.createPane('base').classList.add('base-pane');
  map.getPane('base').style.zIndex = 200;
  for (const [name, z] of [['sat', 380], ['radar', 390], ['field', 400]]) { map.createPane(name).style.zIndex = z; }
  map.getPane('sat').classList.add('sat-pane');
  map.getPane('field').style.pointerEvents = 'none';
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { pane: 'base', maxZoom: 19 }).addTo(map);
  field = new Field(); field.addTo(map);
  map.setView([p.lat, p.lon], 7);
  HANDLERS.forEach(h => map[h] && map[h].disable());
  let t = 0;
  map.on('moveend zoomend', () => { clearTimeout(t); t = setTimeout(() => { if (MODES[mode].kind === 'grid') ensureGrid(false); }, 600); });
  map.on('click', e => {
    if (!full) { setFull(true); return; }
    pin = e.latlng;
    if (pinMarker) pinMarker.setLatLng(pin); else pinMarker = L.circleMarker(pin, { radius: 9, color: C.light ? '#1c2a44' : '#fff', weight: 2.5, fill: false }).addTo(map);
    pointInfo(pin.lat, pin.lng);
  });
  $('tabs').innerHTML = MODES.map(m => `<button>${esc(m.name)}</button>`).join('');
  document.querySelectorAll('#tabs button').forEach((b, i) => b.onclick = () => setMode(i));
  $('backBtn').onclick = () => setFull(false);
  $('expandBtn').innerHTML = ICON.expand; $('expandBtn').setAttribute('aria-label', S.expand);
  $('expandBtn').onclick = () => setFull(true);
  $('zin').onclick = () => map.zoomIn(1);
  $('zout').onclick = () => map.zoomOut(1);
  $('me').onclick = () => map.setView([place().lat, place().lon], 7);
  $('shareBtn').innerHTML = ICON.share; $('shareBtn').setAttribute('aria-label', S.shareVideo); $('shareBtn').onclick = () => shareVideo();
  $('theme').onclick = () => { store.set('mapLight', !store.get('mapLight', true)); applyTheme(); };
  $('playBtn').onclick = () => setPlaying(!playing);
  $('speedBtn').textContent = speedText();
  $('resBtn').textContent = resText();
  $('resBtn').onclick = () => setRes(RES === '0p1' ? '0p25' : '0p1');
  $('speedBtn').onclick = () => { speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length]; store.set('speed', speed); $('speedBtn').textContent = speedText(); if (!playing) setPlaying(true); };
  $('nowBtn').onclick = () => { setPlaying(false); pos = MODES[mode].kind === 'grid' ? (grid ? nowPos(grid) : 0) : Math.max(0, frames().length - 1); show(); };
  $('seek').oninput = () => { setPlaying(false); pos = $('seek').value / STEPS; buzzOnHour(pos); show(); };
  $('info').onclick = () => { $('info').hidden = true; pin = null; if (pinMarker) { map.removeLayer(pinMarker); pinMarker = null; } };
  window.addEventListener('popstate', () => { if (full && location.hash !== '#map') setFull(false, true); });
  applyTheme();
  setMode(Math.min(mode, MODES.length - 1));
  requestAnimationFrame(tick);
  requestAnimationFrame(liveLoop);
}

// ---------- Visitor count ----------
// One hit on GoatCounter each time the page opens: the path and the screen size only.
// GoatCounter works out the country and the device type itself. Nothing is sent while COUNTER is empty.
const COUNTER = 'balkurdi';
function countVisit() {
  if (!COUNTER) return;
  const q = new URLSearchParams({ p: '/iphone', t: 'Sahab web', s: [screen.width, screen.height, devicePixelRatio].join(','), rnd: Date.now() });
  new Image().src = `https://${COUNTER}.goatcounter.com/count?${q}`;
}

// The country of the phone's own location, sent once per opening as an event named
// "country/<name>", so a VPN or the internet provider's address can't change it.
// Only the country is sent: no town, no coordinates.
let countrySent = false;
async function countCountry(lat, lon) {
  if (!COUNTER || countrySent) return;
  countrySent = true;
  const key = 'cc:' + lat.toFixed(1) + ',' + lon.toFixed(1);
  let cc = store.get(key, null);
  if (!cc) { await nameFor(lat, lon); cc = store.get(key, null); }
  if (!cc) return;
  let name = cc;
  try { name = new Intl.DisplayNames(['en'], { type: 'region' }).of(cc) || cc; } catch (e) { }
  const q = new URLSearchParams({ p: 'country/' + name, t: 'Country (from location)', e: 'true', rnd: Date.now() });
  new Image().src = `https://${COUNTER}.goatcounter.com/count?${q}`;
}

// ---------- Start ----------
document.querySelectorAll('[data-t]').forEach(el => { el.textContent = S[el.dataset.t]; });
$('placeBtn').onclick = placesDialog;
$('menuBtn').onclick = menuDialog;
$('menuBtn').setAttribute('aria-label', S.appName);
$('updated').onclick = refresh;
$('dlg').addEventListener('click', e => { if (e.target === $('dlg')) $('dlg').close(); });
window.addEventListener('resize', () => { if (fc) render(); if (map) { drawLegend(); drawTicks(); } });
document.addEventListener('visibilitychange', () => {
  if (document.hidden) return;
  if (fc && Date.now() - fc.fetched > 10 * 60000) refresh();
  // An app opened from the Home Screen stays in memory: ask for a new version each time it comes back.
  if ('serviceWorker' in navigator) navigator.serviceWorker.getRegistration().then(r => r && r.update()).catch(() => { });
});
initMap();
countVisit();
if (location.hash === '#map') { history.replaceState(null, '', location.pathname); setFull(true); }
// Open at once with the last saved forecast, then bring it up to date.
try {
  const p = place(), saved = store.get('fc:' + f4(p.lat) + f4(p.lon), null), p0 = places[Math.min(sel, places.length - 1)];
  if (saved && saved.hours) {
    fc = saved;
    $('placeBtn').textContent = p0.gps ? (gpsPlace ? '📍 ' + gpsPlace.name : S.noLocation) : pname(p);
    render();
  }
} catch (e) { fc = null; }
refresh();
// Keep the page's own files on the phone, so it opens without internet.
if ('serviceWorker' in navigator) {
  // When a new version takes over, load it at once instead of on the next opening.
  const hadOne = !!navigator.serviceWorker.controller;
  let reloaded = false;
  navigator.serviceWorker.addEventListener('controllerchange', () => { if (hadOne && !reloaded) { reloaded = true; location.reload(); } });
  navigator.serviceWorker.register('sw.js', { updateViaCache: 'none' }).then(r => r.update()).catch(() => { });
}

// ---------- Map video ----------
// Sahab: a short video of the map as it plays, to send on WhatsApp or any other app.
// The map is drawn again, frame by frame, onto a canvas that is recorded. Map pictures are
// copied with permission to read them; a layer whose site refuses that is left out of the video.

const VIDEO_FPS = 30, VIDEO_WIDTH = 720;
const corsCache = new Map();
function corsImg(src) {
  if (!corsCache.has(src)) corsCache.set(src, new Promise(res => {
    const i = new Image(); i.crossOrigin = 'anonymous';
    const done = v => { clearTimeout(t); res(v); };
    const t = setTimeout(() => done(null), 8000);
    i.onload = () => done(i); i.onerror = () => done(null); i.src = src;
  }));
  return corsCache.get(src);
}

// The page recolours map pictures with CSS filters; the video does the same by hand.
const tintCache = new Map();
function tinted(img, kind) {
  const key = kind + '|' + img.src;
  if (tintCache.has(key)) return tintCache.get(key);
  const c = document.createElement('canvas'); c.width = img.naturalWidth; c.height = img.naturalHeight;
  const x = c.getContext('2d', { willReadFrequently: true }); x.drawImage(img, 0, 0);
  let d; try { d = x.getImageData(0, 0, c.width, c.height); } catch (e) { tintCache.set(key, null); return null; }
  const p = d.data;
  const gray = (r, g, b, a) => { const l = 0.2126 * r + 0.7152 * g + 0.0722 * b; return [r + (l - r) * a, g + (l - g) * a, b + (l - b) * a]; };
  const bc = (v, br, ct) => Math.max(0, Math.min(255, ((v * br) - 128) * ct + 128));
  for (let i = 0; i < p.length; i += 4) {
    let r = p[i], g = p[i + 1], b = p[i + 2];
    if (kind === 'base-light') { [r, g, b] = gray(r, g, b, 0.88); r = bc(r, 1.06, 0.88); g = bc(g, 1.06, 0.88); b = bc(b, 1.06, 0.88); }
    else if (kind === 'base-dark') { r = 255 - r; g = 255 - g; b = 255 - b; [r, g, b] = gray(r, g, b, 0.75); r = bc(r, 0.78, 1.1); g = bc(g, 0.78, 1.1); b = bc(b, 0.78, 1.1); }
    else if (kind === 'sat-light') { r = bc(255 - r, 1.1, 1.6); g = bc(255 - g, 1.1, 1.6); b = bc(255 - b, 1.1, 1.6); }
    else if (kind === 'sat-dark') { r = bc(r, 0.95, 1.5); g = bc(g, 0.95, 1.5); b = bc(b, 0.95, 1.5); }
    p[i] = r; p[i + 1] = g; p[i + 2] = b;
  }
  x.putImageData(d, 0, 0);
  tintCache.set(key, c);
  return c;
}

const paneImgs = name => [...map.getPane(name).querySelectorAll('img.leaflet-tile')];
async function preloadTiles() {
  const imgs = ['base', 'sat', 'radar'].flatMap(paneImgs).filter(i => i.src);
  await Promise.all(imgs.map(i => corsImg(i.src)));
}

function layerOpacity(el, stop) {
  let o = 1;
  for (let e = el; e && e !== stop; e = e.parentElement) { const v = parseFloat(getComputedStyle(e).opacity); if (!isNaN(v)) o *= v; }
  return o;
}

async function drawPane(x, name, box, s, kind, blend) {
  const pane = map.getPane(name);
  for (const img of paneImgs(name)) {
    const op = layerOpacity(img, pane);
    if (op < 0.01 || !img.src) continue;
    const src = await corsImg(img.src); if (!src) continue;
    const pic = kind ? tinted(src, kind) : src; if (!pic) continue;
    const r = img.getBoundingClientRect();
    x.globalAlpha = op; x.globalCompositeOperation = blend || 'source-over';
    x.drawImage(pic, (r.left - box.left) * s, (r.top - box.top) * s, r.width * s, r.height * s);
  }
  x.globalAlpha = 1; x.globalCompositeOperation = 'source-over';
}

async function drawVideoFrame(x, W, H, box, s) {
  const light = C.light, md = MODES[mode];
  x.fillStyle = light ? '#d8dbdf' : '#0e1422'; x.fillRect(0, 0, W, H);
  await drawPane(x, 'base', box, s, light ? 'base-light' : 'base-dark');
  if (md.kind === 'sat') await drawPane(x, 'sat', box, s, light ? 'sat-light' : 'sat-dark', light ? 'multiply' : 'screen');
  if (md.kind === 'radar') await drawPane(x, 'radar', box, s);
  if (field) for (const cv of [field.cv, field.trail]) {
    const r = cv.getBoundingClientRect();
    if (r.width) x.drawImage(cv, (r.left - box.left) * s, (r.top - box.top) * s, r.width * s, r.height * s);
  }
  // Name, layer and time on top; the colour scale and sources at the bottom.
  const fs = Math.round(W / 27), pad = Math.round(W / 32);
  x.fillStyle = 'rgba(17,26,43,.82)'; x.fillRect(0, 0, W, fs * 2.6);
  x.fillStyle = '#fff'; x.textBaseline = 'middle'; x.direction = RTL ? 'rtl' : 'ltr';
  x.font = '700 ' + fs + 'px ' + FONT; x.textAlign = RTL ? 'right' : 'left';
  x.fillText(S.appName + ' · ' + md.name, RTL ? W - pad : pad, fs * 1.3);
  x.font = '600 ' + fs + 'px ' + FONT; x.textAlign = RTL ? 'left' : 'right';
  x.fillText($('mtime').textContent, RTL ? pad : W - pad, fs * 1.3);
  const lg = $('legend'), bh = fs * 2.4;
  x.fillStyle = 'rgba(17,26,43,.82)'; x.fillRect(0, H - bh, W, bh);
  if (md.legend && lg.width) x.drawImage(lg, pad, H - bh + fs * 0.5, W - 2 * pad, fs * 0.55);
  x.fillStyle = 'rgba(255,255,255,.8)'; x.font = Math.round(fs * 0.7) + 'px ' + FONT; x.textAlign = 'center';
  const src = md.kind === 'grid' ? (grid && grid.region ? 'ECMWF (CC BY 4.0)' : 'Open-Meteo') : md.kind === 'radar' ? 'RainViewer' : 'EUMETSAT';
  x.fillText(src + ' · © OpenStreetMap contributors', W / 2, H - fs * 0.6);
}

let recording = false;
function videoNote(msg, detail) {
  dialog(`<p>${esc(msg)}</p>` + (detail ? `<p class="foot" dir="ltr">${esc(detail)}</p>` : '') + closeRow(), d => { $('closeD').onclick = () => d.close(); });
}

async function shareVideo() {
  $('mtime').textContent = S.recording;
  try { await makeVideo(); } catch (e) { recording = false; videoNote(S.videoFailed, String(e && e.message || e)); }
}

async function makeVideo() {
  if (recording || !map) return;
  const md = MODES[mode], btn = $('shareBtn');
  const g = grid, fr = frames();
  if (md.kind === 'grid' ? !g : fr.length < 2) { videoNote(S.videoWait); return; }
  const mime = ['video/mp4;codecs=avc1', 'video/mp4', 'video/webm;codecs=vp9', 'video/webm'].find(m => window.MediaRecorder && MediaRecorder.isTypeSupported(m));
  const cvTest = document.createElement('canvas');
  if (!mime || !cvTest.captureStream) { videoNote(S.videoUnsupported, window.MediaRecorder ? '' : 'no MediaRecorder'); return; }
  recording = true; btn.disabled = true; btn.classList.add('busy');
  const wasPlaying = playing, oldPos = pos;
  setPlaying(false);
  const label = $('mtime').textContent;
  try {
    $('mtime').textContent = S.recording;
    await preloadTiles();
    const box = $('map').getBoundingClientRect();
    const s = VIDEO_WIDTH / box.width, W = VIDEO_WIDTH, H = Math.round(box.height * s / 2) * 2;
    const cv = document.createElement('canvas'); cv.width = W; cv.height = H;
    const x = cv.getContext('2d');
    // The whole timeline, past days and coming days, at the pace the map plays at its chosen speed.
    let a = 0, b, secs;
    if (md.kind === 'grid') { b = g.times.length - 1; secs = (g.times[b] - g.times[0]) / 3600 * 0.264 / speed; }
    else { b = fr.length - 1; secs = b * 0.7 / speed; }
    secs = Math.max(8, Math.min(60, secs));
    pos = a; show(); await drawVideoFrame(x, W, H, box, s);
    const stream = cv.captureStream(VIDEO_FPS);
    const rec = new MediaRecorder(stream, { mimeType: mime, videoBitsPerSecond: 2_500_000 });
    const parts = []; rec.ondataavailable = e => e.data.size && parts.push(e.data);
    const stopped = new Promise(r => rec.onstop = r);
    rec.start(500);
    const n = Math.round(secs * VIDEO_FPS), t0 = performance.now();
    for (let k = 0; k <= n; k++) {
      pos = a + (b - a) * k / n; show();
      await drawVideoFrame(x, W, H, box, s);
      const wait = t0 + (k + 1) * 1000 / VIDEO_FPS - performance.now();
      await new Promise(r => setTimeout(r, Math.max(0, wait)));
    }
    rec.stop(); await stopped; stream.getTracks().forEach(t => t.stop());
    const type = mime.split(';')[0], ext = type === 'video/mp4' ? 'mp4' : 'webm';
    const file = new File(parts, 'sahab-' + md.id + '.' + ext, { type });
    const url = URL.createObjectURL(file);
    const canShare = navigator.canShare && navigator.canShare({ files: [file] });
    // Sharing needs a fresh tap, so the finished video waits behind a button.
    dialog(`<h3>${esc(S.videoReady)}</h3><video src="${url}" autoplay muted loop playsinline style="display:block;width:100%;max-height:62vh;object-fit:contain;border-radius:16px;background:#000"></video>` +
      closeRow(S.close, (canShare ? `<button class="pill" id="vShare">${esc(S.share)}</button>` : '') + `<a class="pill" id="vSave" href="${url}" download="${file.name}" style="text-decoration:none;display:inline-flex;align-items:center">${esc(S.saveVideo)}</a>`), d => {
      $('closeD').onclick = () => d.close();
      if (canShare) $('vShare').onclick = async () => {
        try { await navigator.share({ files: [file], title: S.appName, text: S.appName + ' · ' + md.name + ' · ' + label }); } catch (e) { /* The share sheet was closed. */ }
      };
      d.addEventListener('close', () => setTimeout(() => URL.revokeObjectURL(url), 60000), { once: true });
    });
  } catch (e) {
    videoNote(S.videoFailed, String(e && e.message || e));
  } finally {
    recording = false; btn.disabled = false; btn.classList.remove('busy');
    pos = oldPos; show(); if (wasPlaying) setPlaying(true);
  }
}
}
