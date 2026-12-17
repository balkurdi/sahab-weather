'use strict';
// Sahab, web version: forecast for a place, and an animated weather map.
// Data: Open-Meteo (forecast, air quality, place search), RainViewer (radar),
// EUMETSAT Meteosat (satellite pictures), OpenStreetMap (map).
{
const $ = id => document.getElementById(id);
const AR = 'ar-u-nu-latn';
const AMMAN = { name: 'عمّان', lat: 31.9539, lon: 35.9106 };
const store = {
  get(k, d) { try { const v = localStorage.getItem('sahab.' + k); return v == null ? d : JSON.parse(v); } catch (e) { return d; } },
  set(k, v) { try { localStorage.setItem('sahab.' + k, JSON.stringify(v)); } catch (e) { } },
};
const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const r0 = v => Math.round(v);
const deg = v => (v == null || isNaN(v)) ? '—' : r0(v) + '°';

// ---------- Weather words ----------
const WMO = {
  0: 'صافٍ', 1: 'صافٍ غالباً', 2: 'غائم جزئياً', 3: 'غائم', 45: 'ضباب', 48: 'ضباب متجمد',
  51: 'رذاذ خفيف', 53: 'رذاذ', 55: 'رذاذ كثيف', 56: 'رذاذ متجمد', 57: 'رذاذ متجمد',
  61: 'مطر خفيف', 63: 'مطر معتدل', 65: 'مطر غزير', 66: 'مطر متجمد', 67: 'مطر متجمد',
  71: 'ثلج خفيف', 73: 'ثلج', 75: 'ثلج كثيف', 77: 'حبيبات ثلج', 80: 'زخات مطر خفيفة',
  81: 'زخات مطر', 82: 'زخات مطر غزيرة', 85: 'زخات ثلج', 86: 'زخات ثلج', 95: 'عاصفة رعدية',
  96: 'عاصفة رعدية مع برد', 99: 'عاصفة رعدية مع برد',
};
const kind = c => c === 0 ? 'clear' : c === 1 ? 'few' : c === 2 ? 'partly' : c === 3 ? 'cloudy'
  : (c === 45 || c === 48) ? 'fog' : [51, 53, 55].includes(c) ? 'drizzle' : [56, 57, 66, 67].includes(c) ? 'sleet'
  : [61, 63, 80, 81].includes(c) ? 'rain' : [65, 82].includes(c) ? 'heavy' : [71, 73, 75, 77, 85, 86].includes(c) ? 'snow'
  : [95, 96, 99].includes(c) ? 'thunder' : 'cloudy';
const WIND_DIR = ['شمالية', 'شمالية شرقية', 'شرقية', 'جنوبية شرقية', 'جنوبية', 'جنوبية غربية', 'غربية', 'شمالية غربية'];
const windDir = d => isNaN(d) ? '' : WIND_DIR[Math.floor(((d + 22.5) % 360) / 45)];
function fmtTime(t, tz, opts) {
  return new Intl.DateTimeFormat(AR, Object.assign({ timeZone: tz || undefined }, opts)).format(new Date(t * 1000));
}
const hhmm = (t, tz) => fmtTime(t, tz, { hour: 'numeric', minute: '2-digit' });
function ago(sec) {
  const m = Math.floor(sec / 60);
  return m < 1 ? 'الآن' : m < 60 ? `قبل ${m} د` : `قبل ${Math.floor(m / 60)} س`;
}
function rateWord(mmQuarter, snow) {
  const r = mmQuarter * 4;
  if (snow) return r < 0.5 ? 'ثلج خفيف' : r < 2.5 ? 'ثلج' : 'ثلج كثيف';
  return r < 0.5 ? 'رذاذ' : r < 2.5 ? 'مطر خفيف' : r < 7.6 ? 'مطر معتدل' : 'مطر غزير';
}
const WET = 0.05;
function minutesWord(sec) {
  const m = Math.round(sec / 60 / 5) * 5;
  return m <= 5 ? 'خلال دقائق' : m < 60 ? `بعد نحو ${m} دقيقة` : m < 75 ? 'بعد نحو ساعة' : `بعد نحو ساعة و${m - 60} دقيقة`;
}
function nextHours(f, now) {
  const ahead = f.quarters.filter(q => q.t + 900 > now).slice(0, 8);
  if (!ahead.length) return ['لا تتوفر بيانات الساعتين القادمتين', false];
  const snow = ahead.some(q => kind(q.code) === 'snow') || kind(f.cur.code) === 'snow';
  const wetNow = f.cur.precip > 0.05 || ahead[0].precip >= WET;
  if (!wetNow) {
    const i = ahead.findIndex(q => q.precip >= WET);
    if (i < 0) return ['لا مطر متوقع خلال الساعتين القادمتين', false];
    const rest = ahead.slice(i);
    const stop = rest.findIndex(q => q.precip < WET);
    const tail = stop > 0 ? `، ويستمر نحو ${stop * 15} دقيقة` : '';
    return [`${rateWord(Math.max(...rest.map(q => q.precip)), snow)} يبدأ ${minutesWord(ahead[i].t - now)}${tail}`, true];
  }
  const stop = ahead.findIndex(q => q.precip < WET);
  const word = rateWord(Math.max(...ahead.map(q => q.precip)), snow);
  if (stop < 0) return [`${word} مستمر خلال الساعتين القادمتين`, true];
  return [`${word} يتوقف ${minutesWord(ahead[stop].t - now)}`, true];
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
    '&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,sunrise,sunset,uv_index_max,wind_speed_10m_max' +
    '&forecast_days=10&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh';
  const o = await getJSON(url);
  const c = o.current, m = o.minutely_15 || { time: [] }, h = o.hourly, d = o.daily;
  const n = v => v == null ? NaN : v;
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
      t, code: d.weather_code[i], max: n(d.temperature_2m_max[i]), min: n(d.temperature_2m_min[i]),
      precip: d.precipitation_sum[i] || 0, prob: d.precipitation_probability_max[i] || 0,
      rise: d.sunrise[i], set: d.sunset[i], uv: n(d.uv_index_max[i]), wind: n(d.wind_speed_10m_max[i]),
    })),
  };
}

// ---------- Places ----------
let places = store.get('places', [{ gps: true, name: 'موقعي' }, AMMAN]);
let sel = store.get('sel', 0);
let gpsPlace = store.get('gps', null);
const place = () => { const p = places[Math.min(sel, places.length - 1)]; return p.gps ? (gpsPlace || AMMAN) : p; };

function locate() {
  return new Promise(res => {
    if (!navigator.geolocation) return res(null);
    navigator.geolocation.getCurrentPosition(
      pos => res({ lat: pos.coords.latitude, lon: pos.coords.longitude }),
      () => res(null), { enableHighAccuracy: false, timeout: 12000, maximumAge: 10 * 60000 });
  });
}

async function nameFor(lat, lon) {
  // Open-Meteo has no reverse lookup, so take the nearest town from a search of nearby names.
  try {
    const o = await getJSON(`https://api.open-meteo.com/v1/forecast?latitude=${f4(lat)}&longitude=${f4(lon)}&current=is_day&timezone=auto`);
    const tz = o.timezone || '';
    return tz.split('/').pop().replace(/_/g, ' ') || 'موقعي';
  } catch (e) { return 'موقعي'; }
}

// ---------- Home screen ----------
let fc = null;

async function refresh() {
  $('updated').textContent = 'جارٍ التحديث…';
  const p0 = places[Math.min(sel, places.length - 1)];
  if (p0.gps) {
    const g = await locate();
    if (g) {
      const known = gpsPlace && Math.abs(gpsPlace.lat - g.lat) < 0.02 && Math.abs(gpsPlace.lon - g.lon) < 0.02;
      gpsPlace = { name: known ? gpsPlace.name : await nameFor(g.lat, g.lon), lat: g.lat, lon: g.lon };
      store.set('gps', gpsPlace);
    }
  }
  const p = place();
  $('placeBtn').textContent = p0.gps ? (gpsPlace ? '📍 ' + gpsPlace.name : 'عمّان (الموقع غير متاح)') : p.name;
  try {
    fc = await fetchForecast(p);
    store.set('fc:' + f4(p.lat) + f4(p.lon), fc);
  } catch (e) {
    fc = store.get('fc:' + f4(p.lat) + f4(p.lon), null);
    if (!fc) { $('updated').textContent = 'تعذّر التحميل. اضغط للمحاولة مجدداً.'; return; }
  }
  render();
}

function render() {
  const f = fc, now = Date.now() / 1000, p = place();
  $('updated').textContent = 'آخر تحديث ' + hhmm(f.fetched / 1000, f.tz) + ' · اضغط للتحديث';
  $('temp').textContent = deg(f.cur.temp);
  $('cond').textContent = WMO[f.cur.code] || '';
  const d0 = f.days[0];
  $('feel').textContent = `المحسوسة ${deg(f.cur.feel)} · العظمى ${deg(d0.max)} · الصغرى ${deg(d0.min)}`;
  drawSymbol($('sym'), kind(f.cur.code), f.cur.day);
  const [txt] = nextHours(f, now);
  $('next').textContent = txt;
  $('nextNote').textContent = quarterIsEstimate(p.lat, p.lon)
    ? 'في هذه المنطقة، المطر كل ربع ساعة تقدير محسوب من التوقعات الساعية.' : '';
  drawNext(f, now);
  let today = 'اليوم ' + (WMO[d0.code] || '') + `، العظمى ${deg(d0.max)} والصغرى ${deg(d0.min)}`;
  if (d0.prob >= 20) today += `، واحتمال المطر ${d0.prob}%`;
  $('today').textContent = today;
  drawHourly(f, now);
  renderDays(f);
  const c = f.cur;
  const rows = [
    ['الرطوبة', c.hum + '%'], ['الرياح', `${windDir(c.dir)} ${r0(c.wind)} كم/س`],
    ['الهبّات', `${r0(c.gust)} كم/س`], ['الضغط', `${r0(c.pres)} هيكتوباسكال`],
    ['الغيوم', c.cloud + '%'], ['الأشعة فوق البنفسجية اليوم', isNaN(d0.uv) ? '—' : r0(d0.uv)],
    ['الشروق', hhmm(d0.rise, f.tz)], ['الغروب', hhmm(d0.set, f.tz)],
  ];
  $('details').innerHTML = rows.map(([a, b]) => `<div><span>${esc(a)}</span>${esc(b)}</div>`).join('');
}

function fitCanvas(cv, w, h) {
  const dpr = window.devicePixelRatio || 1;
  cv.width = Math.round(w * dpr); cv.height = Math.round(h * dpr);
  cv.style.width = w + 'px'; cv.style.height = h + 'px';
  const x = cv.getContext('2d');
  x.setTransform(dpr, 0, 0, dpr, 0, 0);
  return x;
}

// Rain over the next two hours; now is on the right.
function drawNext(f, now) {
  const cv = $('nextChart');
  const w = cv.parentElement.clientWidth - 28, h = 130;
  const x = fitCanvas(cv, w, h);
  const top = 8, bot = h - 22, span = 7200;
  const lvl = mm => Math.min(1, Math.sqrt(mm * 4 / 12));
  x.strokeStyle = 'rgba(255,255,255,.2)'; x.fillStyle = '#a6b1c2'; x.font = '11px sans-serif'; x.textAlign = 'left';
  [['خفيف', 0.5], ['معتدل', 2.5], ['غزير', 7.6]].forEach(([s, r]) => {
    const y = bot - (bot - top) * lvl(r / 4);
    x.beginPath(); x.moveTo(0, y); x.lineTo(w, y); x.stroke();
    x.fillText(s, 2, y - 3);
  });
  const px = t => w - w * Math.min(span, Math.max(0, t - now)) / span;
  const pts = f.quarters.filter(q => q.t + 900 > now - 900).map(q => [px(q.t + 450), bot - (bot - top) * lvl(q.precip)]);
  if (pts.length) {
    x.beginPath(); x.moveTo(w, bot);
    pts.forEach(([a, b]) => x.lineTo(a, b));
    x.lineTo(pts[pts.length - 1][0], bot); x.closePath();
    const g = x.createLinearGradient(0, top, 0, bot);
    g.addColorStop(0, 'rgba(90,167,255,.95)'); g.addColorStop(1, 'rgba(90,167,255,.35)');
    x.fillStyle = g; x.fill();
  }
  x.fillStyle = '#a6b1c2'; x.textAlign = 'center';
  ['الآن', '30 د', '60 د', '90 د', '120 د'].forEach((s, i) => x.fillText(s, Math.min(w - 14, Math.max(14, w - w * i / 4)), h - 4));
}

function drawHourly(f, now) {
  const cv = $('hourly');
  const hrs = f.hours.filter(h => h.t + 3600 > now).slice(0, 48);
  const col = 58, w = hrs.length * col, h = 190;
  const x = fitCanvas(cv, w, h);
  const temps = hrs.map(h => h.temp);
  const lo = Math.min(...temps), hi = Math.max(...temps) + 0.01;
  const cx = i => w - (i + 0.5) * col;
  x.textAlign = 'center';
  let lastDay = null;
  hrs.forEach((hr, i) => {
    const day = fmtTime(hr.t, f.tz, { weekday: 'long' });
    if (lastDay && day !== lastDay) {
      x.strokeStyle = 'rgba(255,255,255,.2)'; x.beginPath(); x.moveTo(cx(i) + col / 2, 0); x.lineTo(cx(i) + col / 2, h); x.stroke();
      x.fillStyle = '#a6b1c2'; x.font = '10px sans-serif'; x.textAlign = 'right'; x.fillText(day, cx(i) + col / 2 - 3, 10); x.textAlign = 'center';
    }
    lastDay = day;
    x.fillStyle = i === 0 ? '#f2f5fa' : '#a6b1c2'; x.font = '13px sans-serif';
    x.fillText(i === 0 ? 'الآن' : fmtTime(hr.t, f.tz, { hour: 'numeric' }), cx(i), 28);
    drawSymbolAt(x, kind(hr.code), hr.day, cx(i), 54, 30);
  });
  const ty = t => 150 - 60 * (t - lo) / (hi - lo);
  x.lineWidth = 2.5; x.strokeStyle = 'rgba(255,255,255,.7)'; x.beginPath();
  hrs.forEach((hr, i) => i ? x.lineTo(cx(i), ty(hr.temp)) : x.moveTo(cx(i), ty(hr.temp))); x.stroke();
  hrs.forEach((hr, i) => {
    const c = C.tempSolid(hr.temp);
    x.fillStyle = `rgb(${c[0]},${c[1]},${c[2]})`; x.beginPath(); x.arc(cx(i), ty(hr.temp), 4, 0, 7); x.fill();
    x.fillStyle = '#f2f5fa'; x.font = '14px sans-serif'; x.fillText(deg(hr.temp), cx(i), ty(hr.temp) - 9);
    if (hr.prob >= 20 || hr.precip >= 0.1) {
      x.fillStyle = '#5aa7ff'; x.font = '12px sans-serif';
      x.fillText(hr.prob + '%', cx(i), 172);
      if (hr.precip >= 0.1) { x.fillStyle = '#a6b1c2'; x.font = '10px sans-serif'; x.fillText(hr.precip.toFixed(1) + ' مم', cx(i), 186); }
    }
  });
  cv.parentElement.scrollLeft = cv.parentElement.scrollWidth;
}

function renderDays(f) {
  const lo = Math.min(...f.days.map(d => d.min)), hi = Math.max(...f.days.map(d => d.max)) + 0.01;
  const wet = f.days.slice(1, 8).filter(d => d.prob >= 50 && d.precip >= 1).map(d => fmtTime(d.t, f.tz, { weekday: 'long' }));
  const w7 = f.days.slice(0, 7);
  const rain = !wet.length ? 'لا أمطار تُذكر هذا الأسبوع' : wet.length === 1 ? 'مطر متوقع يوم ' + wet[0]
    : wet.length <= 3 ? 'مطر متوقع أيام ' + wet.slice(0, -1).join('، ') + ' و' + wet[wet.length - 1] : 'أسبوع ممطر في معظم أيامه';
  $('week').textContent = `${rain}، والحرارة بين ${deg(Math.min(...w7.map(d => d.min)))} و${deg(Math.max(...w7.map(d => d.max)))}`;
  $('days').innerHTML = f.days.map((d, i) => {
    const a = (d.min - lo) / (hi - lo) * 100, b = (d.max - lo) / (hi - lo) * 100;
    const c1 = C.tempSolid(d.min), c2 = C.tempSolid(d.max);
    const name = i === 0 ? 'اليوم' : fmtTime(d.t, f.tz, { weekday: 'long' });
    return `<div class="day" data-i="${i}"><span>${esc(name)}</span><canvas width="34" height="34" data-k="${kind(d.code)}"></canvas>` +
      `<span class="dim">${deg(d.min)}</span><div class="bar"><i style="right:${a}%;left:${100 - b}%;background:linear-gradient(to left,rgb(${c1.slice(0, 3)}),rgb(${c2.slice(0, 3)}))"></i></div>` +
      `<span>${deg(d.max)}</span>${d.prob >= 20 ? `<span class="rain" style="grid-column:2">${d.prob}%</span>` : ''}</div>`;
  }).join('');
  document.querySelectorAll('#days canvas').forEach(cv => drawSymbol(cv, cv.dataset.k, true));
  document.querySelectorAll('#days .day').forEach(el => el.onclick = () => {
    const open = el.querySelector('.dayMore');
    if (open) { open.remove(); return; }
    const d = f.days[+el.dataset.i];
    const m = document.createElement('div'); m.className = 'dayMore';
    m.textContent = `${WMO[d.code] || ''}. احتمال المطر ${d.prob}%، الكمية ${d.precip.toFixed(1)} مم. الرياح حتى ${r0(d.wind)} كم/س. الأشعة فوق البنفسجية ${isNaN(d.uv) ? '—' : r0(d.uv)}. الشروق ${hhmm(d.rise, f.tz)} والغروب ${hhmm(d.set, f.tz)}.`;
    el.appendChild(m);
  });
}

// Weather symbols drawn with plain shapes.
function drawSymbol(cv, k, day) {
  const x = cv.getContext('2d');
  x.clearRect(0, 0, cv.width, cv.height);
  drawSymbolAt(x, k, day, cv.width / 2, cv.height / 2, cv.width * 0.9);
}
function drawSymbolAt(x, k, day, cx, cy, size) {
  const s = size / 2;
  const sun = (a, b, r) => {
    x.fillStyle = '#ffc93c'; x.beginPath(); x.arc(a, b, r, 0, 7); x.fill();
    x.strokeStyle = '#ffc93c'; x.lineWidth = r * 0.22; x.lineCap = 'round';
    for (let i = 0; i < 8; i++) {
      const g = i * Math.PI / 4;
      x.beginPath(); x.moveTo(a + Math.cos(g) * r * 1.35, b + Math.sin(g) * r * 1.35); x.lineTo(a + Math.cos(g) * r * 1.75, b + Math.sin(g) * r * 1.75); x.stroke();
    }
  };
  const moon = (a, b, r) => {
    x.fillStyle = '#e9e4c8'; x.beginPath(); x.arc(a, b, r, 0, 7); x.fill();
    x.globalCompositeOperation = 'destination-out'; x.beginPath(); x.arc(a + r * 0.55, b - r * 0.35, r * 0.85, 0, 7); x.fill();
    x.globalCompositeOperation = 'source-over';
  };
  const cloud = (a, b, r, col) => {
    x.fillStyle = col; x.beginPath();
    x.arc(a - r * 0.45, b + r * 0.1, r * 0.45, 0, 7); x.arc(a + r * 0.05, b - r * 0.2, r * 0.6, 0, 7); x.arc(a + r * 0.55, b + r * 0.12, r * 0.42, 0, 7);
    x.fill(); x.fillRect(a - r * 0.45, b + r * 0.1, r, r * 0.45);
  };
  const drops = (a, b, n) => {
    x.strokeStyle = '#5aa7ff'; x.lineWidth = s * 0.1; x.lineCap = 'round';
    for (let i = 0; i < n; i++) { const dx = a + (i - (n - 1) / 2) * s * 0.32; x.beginPath(); x.moveTo(dx + s * 0.06, b - s * 0.12); x.lineTo(dx - s * 0.06, b + s * 0.12); x.stroke(); }
  };
  const flakes = (a, b) => { x.fillStyle = '#e4f1ff'; for (let i = -1; i <= 1; i++) { x.beginPath(); x.arc(a + i * s * 0.32, b + (i % 2) * s * 0.08, s * 0.08, 0, 7); x.fill(); } };
  const sky = (a, b, r) => day ? sun(a, b, r) : moon(a, b, r * 1.1);
  if (k === 'clear') sky(cx, cy, s * 0.5);
  else if (k === 'few') { sky(cx - s * 0.15, cy - s * 0.15, s * 0.42); cloud(cx + s * 0.25, cy + s * 0.35, s * 0.45, '#e8edf3'); }
  else if (k === 'partly') { sky(cx - s * 0.25, cy - s * 0.3, s * 0.38); cloud(cx + s * 0.1, cy + s * 0.2, s * 0.7, '#e8edf3'); }
  else if (k === 'fog') { cloud(cx, cy - s * 0.2, s * 0.7, '#c5ccd6'); x.strokeStyle = '#c5ccd6'; x.lineWidth = s * 0.1; for (let i = 0; i < 3; i++) { x.beginPath(); x.moveTo(cx - s * 0.7, cy + s * (0.45 + i * 0.2)); x.lineTo(cx + s * 0.7, cy + s * (0.45 + i * 0.2)); x.stroke(); } }
  else if (k === 'drizzle' || k === 'rain' || k === 'heavy') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); drops(cx, cy + s * 0.45, k === 'drizzle' ? 2 : k === 'rain' ? 3 : 4); }
  else if (k === 'snow') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); flakes(cx, cy + s * 0.5); }
  else if (k === 'sleet') { cloud(cx, cy - s * 0.25, s * 0.75, '#dde3ea'); drops(cx - s * 0.2, cy + s * 0.45, 2); flakes(cx + s * 0.25, cy + s * 0.5); }
  else if (k === 'thunder') {
    cloud(cx, cy - s * 0.25, s * 0.75, '#9aa6b6');
    x.fillStyle = '#ffd23f'; x.beginPath(); x.moveTo(cx + s * 0.05, cy); x.lineTo(cx - s * 0.2, cy + s * 0.45); x.lineTo(cx, cy + s * 0.45); x.lineTo(cx - s * 0.12, cy + s * 0.85); x.lineTo(cx + s * 0.25, cy + s * 0.3); x.lineTo(cx + s * 0.05, cy + s * 0.3); x.closePath(); x.fill();
  } else { cloud(cx + s * 0.25, cy - s * 0.2, s * 0.55, '#9aa6b6'); cloud(cx - s * 0.05, cy + s * 0.15, s * 0.75, '#dde3ea'); }
}

// ---------- Dialogs: places and menu ----------
function dialog(html, wire) {
  const d = $('dlg');
  $('dlgBody').innerHTML = html;
  wire && wire(d);
  if (!d.open) d.showModal();
}
function placesDialog() {
  dialog('<h3>الأماكن</h3><div class="list">' + places.map((p, i) =>
    `<button data-i="${i}">${i === sel ? '✓ ' : ''}${esc(p.gps ? 'موقعي الحالي' : p.name)}</button>`).join('') +
    '</div><div class="row"><button class="pill" id="addP">إضافة مكان</button><button class="pill" id="delP">حذف</button><button class="pill" id="closeD">إغلاق</button></div>', d => {
    d.querySelectorAll('.list button').forEach(b => b.onclick = () => { sel = +b.dataset.i; store.set('sel', sel); d.close(); refresh(); });
    $('closeD').onclick = () => d.close();
    $('addP').onclick = searchDialog;
    $('delP').onclick = () => dialog('<h3>حذف مكان</h3><div class="list">' + places.map((p, i) => p.gps ? '' :
      `<button data-i="${i}">✕ ${esc(p.name)}</button>`).join('') + '</div><div class="row"><button class="pill" id="closeD">تم</button></div>', d2 => {
      d2.querySelectorAll('.list button').forEach(b => b.onclick = () => {
        places.splice(+b.dataset.i, 1); sel = 0; store.set('places', places); store.set('sel', 0); placesDialog();
      });
      $('closeD').onclick = () => { d2.close(); refresh(); };
    });
  });
}
function searchDialog() {
  dialog('<h3>إضافة مكان</h3><input id="q" placeholder="اسم المدينة" autocomplete="off"><div class="list" id="res"></div><div class="row"><button class="pill" id="closeD">إلغاء</button></div>', d => {
    $('closeD').onclick = () => d.close();
    let timer = 0;
    $('q').oninput = () => {
      clearTimeout(timer);
      const q = $('q').value.trim();
      if (q.length < 2) return;
      timer = setTimeout(async () => {
        try {
          const o = await getJSON('https://geocoding-api.open-meteo.com/v1/search?name=' + encodeURIComponent(q) + '&count=15&language=ar&format=json');
          const res = (o.results || []).map(r => ({ name: r.name, sub: [r.admin1, r.country].filter(Boolean).join('، '), lat: r.latitude, lon: r.longitude }));
          $('res').innerHTML = res.map((r, i) => `<button data-i="${i}">${esc(r.name)} <span class="dim small">${esc(r.sub)}</span></button>`).join('') || '<p class="dim">لا نتائج</p>';
          $('res').querySelectorAll('button').forEach(b => b.onclick = () => {
            const r = res[+b.dataset.i];
            places.push({ name: r.name, lat: r.lat, lon: r.lon });
            sel = places.length - 1; store.set('places', places); store.set('sel', sel);
            d.close(); refresh();
          });
        } catch (e) { $('res').innerHTML = '<p class="dim">تعذّر البحث</p>'; }
      }, 350);
    };
    setTimeout(() => $('q').focus(), 50);
  });
}
function menuDialog() {
  dialog('<h3>سحاب</h3><div class="list"><button id="mPlaces">الأماكن</button><button id="mRefresh">تحديث الآن</button><button id="mAbout">حول البرنامج والمصادر</button></div><div class="row"><button class="pill" id="closeD">إغلاق</button></div>', d => {
    $('closeD').onclick = () => d.close();
    $('mPlaces').onclick = placesDialog;
    $('mRefresh').onclick = () => { d.close(); refresh(); };
    $('mAbout').onclick = () => dialog('<h3>حول سحاب</h3><p>تطبيق طقس شخصي. التوقعات من Open-Meteo (CC BY 4.0)، وجودة الهواء من Open-Meteo، والرادار من RainViewer (آخر ساعتين، تغطية محدودة في المنطقة)، وصور الغيوم من أقمار Meteosat التابعة لـ EUMETSAT للاستخدام الشخصي، والخريطة © OpenStreetMap contributors.</p><p class="dim small">في الأردن، المطر كل ربع ساعة تقدير محسوب من التوقعات الساعية، وليس قياساً مباشراً.</p><div class="row"><button class="pill" id="closeD">إغلاق</button></div>', d2 => { $('closeD').onclick = () => d2.close(); });
  });
}

// ---------- Map ----------
const STEPS = 20;
let map = null, mode = store.get('mapMode', 2), playing = true, pos = 0, hold = 0;
let radar = [], radarAt = 0, sat = [], satAt = 0, grid = null, gridBusy = false, lastGridTry = 0, pin = null, pinMarker = null;
const tf = v => r0(v) + '°';
const TEMP_LEGEND = { fn: C.temp, from: -10, to: 45, ticks: [[-10, '-10°'], [0, '0°'], [10, '10°'], [20, '20°'], [30, '30°'], [40, '40°']] };
const MODES = [
  { name: 'الرادار', kind: 'radar', legend: { fn: C.rain, from: 0.1, to: 34, ticks: [[0.6, 'خفيف'], [4, 'معتدل'], [16, 'غزير'], [31, 'شديد']] }, note: 'رادار المطر لآخر ساعتين من RainViewer. التغطية فوق الأردن والمنطقة محدودة.' },
  { name: 'صور الغيوم', kind: 'sat', legend: null, note: 'صور Meteosat بالأشعة تحت الحمراء لآخر 3 ساعات. يحتوي على بيانات EUMETSAT Meteosat ' + new Date().getFullYear() + '.' },
  { name: 'المطر', kind: 'grid', key: 'precip', fn: C.precip, under: ['cloud', C.cloudUnder], legend: { fn: C.rain, from: 0.1, to: 34, ticks: [[0.6, 'خفيف'], [4, 'معتدل'], [16, 'غزير'], [31, 'شديد']] }, note: 'المطر والثلج المتوقعان مع الغيوم، من أمس حتى 6 أيام قادمة. الثلج بلون فاتح.' },
  { name: 'الحرارة', kind: 'grid', key: 'temp', fn: C.temp, label: tf, legend: TEMP_LEGEND, note: 'درجة الحرارة المتوقعة على ارتفاع مترين.' },
  { name: 'المحسوسة', kind: 'grid', key: 'feel', fn: C.temp, label: tf, legend: TEMP_LEGEND, note: 'الحرارة كما يشعر بها الجسم مع الرياح والرطوبة.' },
  { name: 'الرياح', kind: 'grid', key: 'wind', fn: C.wind, particles: true, legend: { fn: C.wind, from: 0, to: 90, ticks: [[0, '0'], [20, '20'], [40, '40'], [60, '60'], [85, 'كم/س']] }, note: 'اتجاه الرياح وسرعتها على ارتفاع 10 أمتار. الخطوط تتحرك مع الرياح.' },
  { name: 'الغيوم', kind: 'grid', key: 'cloud', fn: C.cloud, legend: { fn: C.cloud, from: 0, to: 100, ticks: [[10, 'صافٍ'], [50, '50%'], [95, 'غائم']] }, note: 'نسبة الغيوم المتوقعة.' },
  { name: 'جودة الهواء', kind: 'grid', key: 'aqi', fn: C.aqi, label: v => '' + r0(v), legend: { fn: C.aqi, from: 0, to: 300, ticks: [[25, 'جيدة'], [100, 'متوسطة'], [175, 'غير صحية'], [280, 'خطرة']] }, note: 'مؤشر جودة الهواء الأمريكي.' },
  { name: 'الغبار', kind: 'grid', key: 'dust', fn: C.dust, legend: { fn: C.dust, from: 20, to: 1500, ticks: [[50, 'خفيف'], [250, 'متوسط'], [1200, 'كثيف']] }, note: 'الغبار قرب الأرض، ميكروغرام لكل متر مكعب.' },
  { name: 'نقطة الندى', kind: 'grid', key: 'dew', fn: C.temp, label: tf, legend: TEMP_LEGEND, note: 'نقطة الندى: كلما ارتفعت زادت الرطوبة.' },
  { name: 'الأشعة فوق البنفسجية', kind: 'grid', key: 'uv', fn: C.uv, label: v => v < 0.5 ? '' : '' + r0(v), legend: { fn: C.uv, from: 0, to: 12, ticks: [[1.5, 'منخفض'], [4.5, 'متوسط'], [7, 'عالٍ'], [10, 'عالٍ جداً']] }, note: 'مؤشر الأشعة فوق البنفسجية.' },
  { name: 'الضغط', kind: 'grid', key: 'pres', fn: C.pres, label: v => '' + r0(v), legend: { fn: C.pres, from: 985, to: 1040, ticks: [[990, 'منخفض'], [1013, '1013'], [1035, 'مرتفع']] }, note: 'الضغط الجوي عند سطح البحر، هيكتوباسكال.' },
];

// Web Mercator, whole world = 1.
const mercY = lat => { const r = Math.max(-85, Math.min(85, lat)) * Math.PI / 180; return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2; };
const mercLat = y => Math.atan(Math.sinh(Math.PI * (1 - 2 * y))) * 180 / Math.PI;

const VARS = { temp: 'temperature_2m', feel: 'apparent_temperature', rain: 'precipitation', wind: 'wind_speed_10m', dir: 'wind_direction_10m', cloud: 'cloud_cover', dew: 'dew_point_2m', uv: 'uv_index', pres: 'pressure_msl', snow: 'snowfall' };

const GRID_HOURS = '&past_hours=24&forecast_hours=144';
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
// Air quality is a separate download, made only when an air layer or a tapped point needs it.
async function addAir(g) {
  if (g.F.aqi || g.airBusy) return;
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
  const out = new Float32Array(g.nx * g.ny);
  for (let k = 0; k < out.length; k++) out[k] = f[a][k] + (f[b][k] - f[a][k]) * t;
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
    const sc = 10, bw = (g.nx - 1) * sc + 1, bh = (g.ny - 1) * sc + 1;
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
    const sx = Math.abs(b.x - a.x) / (g.nx - 1) < 48 ? 2 : 1, sy = Math.abs(b.y - a.y) / (g.ny - 1) < 36 ? 2 : 1;
    for (let j = 1; j < g.ny - 1; j += sy) for (let i = 1; i < g.nx - 1; i += sx) {
      const t = v[j * g.nx + i]; if (isNaN(t)) continue;
      const p = m.latLngToContainerPoint([g.lats[j], g.lons[i]]);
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
      let t = Math.max(a, e - 4 * 3600); t = a + Math.ceil((t - a) / st) * st;
      for (; t <= e; t += st) out.push(t);
    } else { const t = Date.parse(b[0]) / 1000; if (!isNaN(t)) out.push(t); }
  }
  return [...new Set(out)].sort((p, q) => p - q);
}
const isoZ = t => new Date(t * 1000).toISOString();

async function loadRadar() {
  if (radar.length && Date.now() - radarAt < 5 * 60000) return afterFrames();
  $('mtime').textContent = 'جارٍ تحميل الرادار…';
  try {
    const o = await getJSON('https://api.rainviewer.com/public/weather-maps.json');
    radar.forEach(f => map.removeLayer(f.layer));
    radar = o.radar.past.map(f => ({
      time: f.time,
      layer: L.tileLayer(o.host + f.path + '/512/{z}/{x}/{y}/2/1_1.png', { pane: 'radar', tileSize: 256, maxNativeZoom: 7, maxZoom: 14, opacity: 0, crossOrigin: false }),
    }));
    radarAt = Date.now();
    if (MODES[mode].kind === 'radar') afterFrames();
  } catch (e) { if (MODES[mode].kind === 'radar') $('mtime').textContent = 'تعذّر تحميل الرادار. تحقق من الإنترنت.'; }
}

async function loadSat() {
  if (sat.length && Date.now() - satAt < 10 * 60000) return afterFrames();
  $('mtime').textContent = 'جارٍ تحميل صور القمر الصناعي…';
  let ws = 'msg_iodc', times = [];
  // The Indian Ocean satellite sits closer to Jordan; the 0° one is the fallback.
  for (const w of ['msg_iodc', 'msg_fes']) {
    try {
      const r = await fetch(`https://view.eumetsat.int/geoserver/${w}/ir108/ows?service=WMS&version=1.3.0&request=GetCapabilities`);
      times = satTimes(await r.text()).slice(-13);
      if (times.length) { ws = w; break; }
    } catch (e) { /* The service may not allow this page to read its list; guess the times below. */ }
  }
  if (!times.length) {
    // Pictures come every 15 minutes and appear about half an hour later.
    const last = Math.floor((Date.now() / 1000 - 40 * 60) / 900) * 900;
    times = [...Array(13)].map((_, i) => last - (12 - i) * 900);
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
  const v = visible(), span = v[2] - v[0];
  const g = grid;
  const fresh = g && Date.now() - g.fetched < 90 * 60000;
  const fits = g && v[0] >= g.lons[0] && v[2] <= g.lons[g.nx - 1] && v[1] >= g.lats[g.ny - 1] && v[3] <= g.lats[0] && (g.lons[g.nx - 1] - g.lons[0]) < span * 3.5;
  if (!force && fresh && fits) { if (needsAir()) addAir(g); afterGrid(); then && then(); return; }
  if (gridBusy || Date.now() - lastGridTry < 4000) return;
  if (span > 300) { if (MODES[mode].kind === 'grid') $('mtime').textContent = 'قرّب الخريطة قليلاً لعرض التوقعات'; return; }
  gridBusy = true; lastGridTry = Date.now();
  if (MODES[mode].kind === 'grid') $('mtime').textContent = 'جارٍ تحميل التوقعات…';
  const mx = span * 0.25, my = (v[3] - v[1]) * 0.25;
  const lon0 = v[0] - mx, lon1 = v[2] + mx, lat0 = Math.max(-80, v[1] - my), lat1 = Math.min(80, v[3] + my);
  const aspect = Math.abs(mercY(lat0) - mercY(lat1)) / Math.abs((lon1 - lon0) / 360);
  const nx = 18, ny = Math.max(8, Math.min(28, Math.floor(nx * aspect)));
  let res = null;
  try { res = await fetchGrid(lon0, lat0, lon1, lat1, nx, ny); } catch (e) { }
  gridBusy = false;
  if (res) { grid = res; pos = 0; field && field.clearTrail(); if (needsAir()) addAir(res); }
  if (MODES[mode].kind === 'grid') { if (!res) $('mtime').textContent = 'تعذّر تحميل التوقعات. تحقق من الإنترنت.'; else afterGrid(); }
  if (res && then) then();
}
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
  $('mnote').textContent = MODES[mode].note + (grid.model ? ' النموذج: ECMWF بدقة 9 كم.' : '') + ' البيانات عبر Open-Meteo. © OpenStreetMap contributors';
  drawTicks();
  show();
}
// Day marks under the time slider, with the present moment in orange. Time runs right to left.
function drawTicks() {
  const cv = $('ticks'), w = cv.clientWidth, x = fitCanvas(cv, w, 22);
  const md = MODES[mode], inset = 12, span = w - 2 * inset;
  let times, step;
  if (md.kind === 'grid') { if (!grid) return; times = grid.times; step = 3600; }
  else { const f = frames(); if (f.length < 2) return; times = f.map(fr => fr.time); step = 0; }
  const t0 = times[0], t1 = times[times.length - 1];
  const px = t => w - inset - span * (t - t0) / (t1 - t0);
  x.font = '11px sans-serif'; x.textAlign = 'center'; x.fillStyle = '#a6b1c2'; x.strokeStyle = 'rgba(166,177,194,.6)'; x.lineWidth = 1;
  if (step) {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    let last = '';
    for (let t = t0; t <= t1; t += 3600) {
      const h = +fmtTime(t, tz, { hour: 'numeric', hourCycle: 'h23' });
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
    const i = Math.floor(pos), t = grid.times[i] + (pos - i) * 3600;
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

function setPlaying(p) { playing = p; $('playBtn').textContent = p ? '❚❚' : '▶'; }

let lastTick = 0;
function tick(ts) {
  requestAnimationFrame(tick);
  if ($('mapView').hidden || !map) return;
  const md = MODES[mode];
  if (md.particles && field) field.step();
  if (!playing || ts - lastTick < 33) return;
  lastTick = ts;
  const last = md.kind === 'grid' ? (grid ? grid.times.length - 1 : 0) : frames().length - 1;
  if (last <= 0) return;
  if (hold > 0) { if (--hold === 0) { pos = md.kind === 'grid' ? nowPos(grid) : 0; show(); } return; }
  // Pictures: one every 0.7 s. Forecast: one hour every 0.8 s.
  pos += md.kind === 'grid' ? 1 / 8 : 1 / 21;
  if (pos >= last) { pos = last; hold = 45; }
  show();
}

function drawLegend() {
  const md = MODES[mode], cv = $('legend'), lg = md.legend;
  const w = cv.clientWidth, x = fitCanvas(cv, w, 10);
  const tx = $('legendText');
  if (!lg) {
    x.fillStyle = C.light ? '#465469' : '#f0f4fa'; x.fillRect(0, 0, w, 10);
    tx.innerHTML = '<span style="right:50%">غيوم حقيقية من القمر الصناعي</span>'; return;
  }
  const n = 60;
  for (let i = 0; i < n; i++) {
    const v = lg.from + (lg.to - lg.from) * (i + 0.5) / n, c = lg.fn(v);
    x.fillStyle = c ? `rgb(${c[0]},${c[1]},${c[2]})` : 'rgba(255,255,255,.13)';
    x.fillRect(w - (i + 1) * w / n, 0, w / n + 0.5, 10);
  }
  tx.innerHTML = lg.ticks.map(([v, s]) => {
    const r = Math.max(6, Math.min(94, (v - lg.from) / (lg.to - lg.from) * 100));
    return `<span style="right:${r}%">${esc(s)}</span>`;
  }).join('');
}

function setMode(m) {
  mode = m; store.set('mapMode', m);
  document.querySelectorAll('#tabs button').forEach((b, i) => b.classList.toggle('on', i === m));
  const md = MODES[m];
  [...radar, ...sat].forEach(f => f.layer.setOpacity(0));
  if (md.kind !== 'radar') radar.forEach(f => map.removeLayer(f.layer));
  if (md.kind !== 'sat') sat.forEach(f => map.removeLayer(f.layer));
  field.clearTrail();
  $('mnote').textContent = md.note + (md.kind === 'grid' ? ' البيانات عبر Open-Meteo.' : '') + ' © OpenStreetMap contributors';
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
  if (!g || isNaN(gAt(g, 'temp', 0, lat, lon))) {
    info.textContent = 'جارٍ تحميل التوقعات لهذه النقطة…';
    ensureGrid(false, () => pin && pointInfo(pin.lat, pin.lng));
    return;
  }
  const p = MODES[mode].kind === 'grid' ? pos : nowPos(g);
  const v = k => gAt(g, k, p, lat, lon);
  const i = Math.floor(p), t = g.times[i] + (p - i) * 3600;
  const pr = v('precip'), u = v('u'), w = v('v');
  const dir = (Math.atan2(-u, -w) * 180 / Math.PI + 360) % 360;
  let s = 'هذه النقطة، ' + fmtTime(t, null, { weekday: 'long', hour: 'numeric', minute: '2-digit' }) + '\n';
  s += `الحرارة ${deg(v('temp'))}، والمحسوسة ${deg(v('feel'))}\n`;
  s += pr <= -0.1 ? `ثلج ${(-pr).toFixed(1)} مم/س` : pr >= 0.1 ? `مطر ${pr.toFixed(1)} مم/س` : 'بلا مطر';
  s += `، رياح ${windDir(dir)} ${r0(Math.hypot(u, w))} كم/س\n`;
  s += `الغيوم ${r0(v('cloud'))}%، الندى ${deg(v('dew'))}، الضغط ${r0(v('pres'))}`;
  const aqi = v('aqi'); if (!isNaN(aqi)) s += `، جودة الهواء ${r0(aqi)}`;
  info.textContent = s + '\nاضغط هنا للإغلاق';
}

function applyTheme() {
  const light = store.get('mapLight', true);
  C.light = light;
  const mv = $('mapView');
  mv.classList.toggle('light', light); mv.classList.toggle('dark', !light);
  field && field.redraw();
  drawLegend();
}

function openMap() {
  $('home').hidden = true; $('mapView').hidden = false;
  const p = place();
  if (!map) {
    map = L.map('map', { zoomControl: false, attributionControl: false, zoomSnap: 0.25, maxZoom: 14, minZoom: 2, worldCopyJump: true });
    map.createPane('base').classList.add('base-pane');
    map.getPane('base').style.zIndex = 200;
    for (const [name, z] of [['sat', 380], ['radar', 390], ['field', 400]]) { map.createPane(name).style.zIndex = z; }
    map.getPane('sat').classList.add('sat-pane');
    map.getPane('field').style.pointerEvents = 'none';
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { pane: 'base', maxZoom: 19 }).addTo(map);
    field = new Field(); field.addTo(map);
    map.setView([p.lat, p.lon], 7);
    L.circleMarker([p.lat, p.lon], { radius: 6, color: '#fff', weight: 3, fillColor: '#2f7cf6', fillOpacity: 1 }).addTo(map);
    let t = 0;
    map.on('moveend zoomend', () => { clearTimeout(t); t = setTimeout(() => { if (MODES[mode].kind === 'grid') ensureGrid(false); }, 600); });
    map.on('click', e => {
      pin = e.latlng;
      if (pinMarker) pinMarker.setLatLng(pin); else pinMarker = L.circleMarker(pin, { radius: 9, color: C.light ? '#1c2a44' : '#fff', weight: 2.5, fill: false }).addTo(map);
      pointInfo(pin.lat, pin.lng);
    });
    $('tabs').innerHTML = MODES.map(m => `<button>${esc(m.name)}</button>`).join('');
    document.querySelectorAll('#tabs button').forEach((b, i) => b.onclick = () => setMode(i));
    $('backBtn').onclick = () => { $('mapView').hidden = true; $('home').hidden = false; };
    $('zin').onclick = () => map.zoomIn(1);
    $('zout').onclick = () => map.zoomOut(1);
    $('me').onclick = () => map.setView([place().lat, place().lon], 7);
    $('theme').onclick = () => { store.set('mapLight', !store.get('mapLight', true)); applyTheme(); };
    $('playBtn').onclick = () => setPlaying(!playing);
    $('nowBtn').onclick = () => { setPlaying(false); pos = MODES[mode].kind === 'grid' ? (grid ? nowPos(grid) : 0) : Math.max(0, frames().length - 1); show(); };
    $('seek').oninput = () => { setPlaying(false); pos = $('seek').value / STEPS; show(); };
    $('info').onclick = () => { $('info').hidden = true; pin = null; if (pinMarker) { map.removeLayer(pinMarker); pinMarker = null; } };
    applyTheme();
    setMode(Math.min(mode, MODES.length - 1));
    requestAnimationFrame(tick);
  } else {
    map.invalidateSize();
  }
}

// ---------- Start ----------
$('placeBtn').onclick = placesDialog;
$('menuBtn').onclick = menuDialog;
$('updated').onclick = refresh;
$('mapBtn').onclick = openMap;
$('dlg').addEventListener('click', e => { if (e.target === $('dlg')) $('dlg').close(); });
window.addEventListener('resize', () => { if (fc) render(); if (map) { drawLegend(); drawTicks(); } });
document.addEventListener('visibilitychange', () => { if (!document.hidden && fc && Date.now() - fc.fetched > 20 * 60000) refresh(); });
if (location.hash === '#map') openMap();
refresh();
}
