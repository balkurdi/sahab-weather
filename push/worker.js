// Sahab push service, on Cloudflare Workers: sends the iPhone page its alerts.
//  - Rain soon: rain expected within the hour at the chosen place (the same rule as the Samsung app).
//  - Morning summary: once a day after the chosen hour, before 11.
//  - Frost, snow, strong wind and dust, morning fog: once for the day each is about.
//  - Temperature drop: in the evening, when tomorrow's high is well below today's.
//  - Pink band: the wide map's pink colour (rain of 4 mm an hour or more) forecast over the place; again
//    whenever a new forecast moves it by three hours or more or drops it; and about three hours before.
// Forecast: Open-Meteo. Pink band: the same ECMWF file the map shows, read from the published page.
// Each phone's subscription is kept in KV under "sub:<hash of its push address>".

const ORIGIN = 'https://balkurdi.github.io';
const SITE = ORIGIN + '/sohob-weather/';
const DATA = SITE + 'data/';
const PINK = 4;           // mm an hour
const WET = 0.05;         // mm in 15 minutes, as in the app
const PUSH_HOSTS = [/^web\.push\.apple\.com$/, /^fcm\.googleapis\.com$/, /^updates\.push\.services\.mozilla\.com$/, /\.notify\.windows\.com$/, /\.push\.apple\.com$/];

export default {
  async fetch(req, env) {
    const cors = {
      'Access-Control-Allow-Origin': ORIGIN, 'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type', 'Access-Control-Max-Age': '86400',
    };
    const json = (o, status = 200) => new Response(JSON.stringify(o), { status, headers: { ...cors, 'Content-Type': 'application/json' } });
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });
    const path = new URL(req.url).pathname;
    try {
      if (req.method === 'GET' && path === '/vapid') return json({ key: (await vapid(env)).pub });
      // What happened lately, for checking: times, push service hosts and answers only.
      if (req.method === 'GET' && path === '/status') {
        const list = await env.SUBS.list({ prefix: 'sub:' });
        return json({ phones: list.keys.length, analysisSpend: +(await env.SUBS.get('anspend:' + new Date().toISOString().slice(0, 7)) || 0), log: (await env.SUBS.get('log', 'json')) || [] });
      }
      // The forecaster's analysis for today and the next two days, written once a day per place.
      if (req.method === 'GET' && path === '/analysis') {
        const q = new URL(req.url).searchParams;
        return json(await analysis(env, +q.get('lat'), +q.get('lon'), q.get('tz') || 'Asia/Amman', q.get('name') || ''));
      }
      if (req.method !== 'POST') return json({ error: 'not found' }, 404);
      const body = await req.json();
      const sub = body.sub || {};
      if (!okEndpoint(sub.endpoint)) return json({ error: 'bad subscription' }, 400);
      const key = 'sub:' + await hash(sub.endpoint);
      if (path === '/unsubscribe') { await env.SUBS.delete(key); return json({ ok: true }); }
      if (path === '/subscribe') {
        if (!sub.keys || !sub.keys.p256dh || !sub.keys.auth) return json({ error: 'bad subscription' }, 400);
        const old = (await env.SUBS.get(key, 'json')) || {};
        const lat = +body.lat, lon = +body.lon;
        if (!isFinite(lat) || !isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return json({ error: 'bad place' }, 400);
        const moved = Math.abs((old.lat ?? 999) - lat) > 0.01 || Math.abs((old.lon ?? 999) - lon) > 0.01;
        const s = {
          ...old, sub: { endpoint: sub.endpoint, keys: { p256dh: sub.keys.p256dh, auth: sub.keys.auth } },
          lat, lon, name: String(body.name || '').slice(0, 60), lang: body.lang === 'en' ? 'en' : 'ar',
          tz: String(body.tz || 'Asia/Amman').slice(0, 60), fahr: !!body.fahr, res: body.res === '0p25' ? '0p25' : '0p1',
          rain: !!body.rain, pink: !!body.pink, morning: [0, 6, 7, 8].includes(+body.morning) ? +body.morning : 0,
          drop: [0, 4, 6, 8].includes(+body.drop) ? +body.drop : 0,
          frost: !!body.frost, snow: !!body.snow, wind: !!body.wind, fog: !!body.fog,
        };
        // A new place starts the pink band afresh.
        if (moved || !s.pink) { s.pinkAt = 0; s.pinkSoon = 0; s.pinkBuilt = ''; }
        await env.SUBS.put(key, JSON.stringify(s));
        let sent = 0;
        if (body.test) {
          const ar = s.lang === 'ar';
          sent = await send(env, s.sub, { title: ar ? 'سُحُب' : 'Sohob', body: ar ? 'الإشعارات تعمل على هذا الهاتف.' : 'Notifications work on this phone.', tag: 'test' });
        }
        await note(env, { at: new Date().toISOString(), what: 'subscribe', host: new URL(sub.endpoint).hostname, test: !!body.test, sent });
        return json({ ok: true, sent });
      }
      return json({ error: 'not found' }, 404);
    } catch (e) {
      return json({ error: 'failed' }, 500);
    }
  },

  async scheduled(event, env, ctx) {
    ctx.waitUntil(run(env));
  },
};

function okEndpoint(e) {
  try { const u = new URL(e); return u.protocol === 'https:' && PUSH_HOSTS.some(r => r.test(u.hostname)); } catch (_) { return false; }
}

async function run(env) {
  const list = await env.SUBS.list({ prefix: 'sub:' });
  const maps = {};
  for (const k of list.keys) {
    const s = await env.SUBS.get(k.name, 'json');
    if (!s) continue;
    const before = JSON.stringify(s);
    let gone = false;
    try { gone = await checkOne(env, s, maps); } catch (_) { }
    if (gone) await env.SUBS.delete(k.name);
    else if (JSON.stringify(s) !== before) await env.SUBS.put(k.name, JSON.stringify(s));
    // Early morning: write the day's analysis ahead, so it is ready when the phone opens.
    try { if (!gone && +parts(Date.now() / 1000, s.tz).hour === 5) await analysis(env, s.lat, s.lon, s.tz, s.name); } catch (_) { }
  }
}

// ---------- Forecaster's analysis (Google Gemini, free tier): once a day per place, kept in KV ----------
// Only forecast numbers and the place name go to Google. The key is the GEMINI_API_KEY secret.
const MODELS = ['gemini-3.8-flash', 'gemini-3.5-flash-lite'];
const DAILY_CAP = 4;    // new analyses a day for the whole service: one per place, at most four places
// A hard limit of 5 dollars a month: the cost of each answer is added up from Google's token counts
// and prices, and no new analysis is written for the rest of the month once it nears the limit.
const MONTH_LIMIT = 5, MONTH_STOP = 4.8;
const PRICE = { 'gemini-3.8-flash': [1.5, 7.5], 'gemini-3.5-flash-lite': [0.3, 2.5] };  // dollars per million tokens in, out

function okTz(tz) { try { new Intl.DateTimeFormat('en', { timeZone: tz }); return true; } catch (_) { return false; } }

async function analysis(env, lat, lon, tz, name) {
  if (!isFinite(lat) || !isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return { error: 'bad place' };
  if (!okTz(tz)) tz = 'Asia/Amman';
  if (!env.GEMINI_API_KEY) return { error: 'nokey' };
  const la = Math.round(lat * 10) / 10, lo = Math.round(lon * 10) / 10;
  const today = parts(Date.now() / 1000, tz).day;
  const key = `an:${STYLE}:${la}:${lo}:${today}`;
  const have = await env.SUBS.get(key, 'json');
  if (have) return have;
  const capKey = 'ancap:' + new Date().toISOString().slice(0, 10);
  const used = +(await env.SUBS.get(capKey) || 0);
  if (used >= DAILY_CAP) return { error: 'busy' };
  const monthKey = 'anspend:' + new Date().toISOString().slice(0, 7);
  if (+(await env.SUBS.get(monthKey) || 0) >= MONTH_STOP) return { error: 'budget' };
  await env.SUBS.put(capKey, String(used + 1), { expirationTtl: 172800 });
  const data = await analysisData(la, lo);
  const out = await gemini(env, analysisPrompt(data, String(name).slice(0, 60)));
  const res = { ar: out.ar, en: out.en, day4: data.day4, date: today, at: new Date().toISOString(), model: out.model };
  await env.SUBS.put(key, JSON.stringify(res), { expirationTtl: 129600 });
  return res;
}

async function analysisData(lat, lon) {
  const u = `https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}` +
    '&hourly=temperature_2m,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,cloud_cover,relative_humidity_2m' +
    '&daily=weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_min,precipitation_sum,precipitation_hours,' +
    'precipitation_probability_max,snowfall_sum,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,uv_index_max' +
    '&forecast_days=5&timezone=auto&wind_speed_unit=kmh';
  const r = await fetch(u);
  if (!r.ok) throw new Error('forecast ' + r.status);
  const o = await r.json();
  const d = o.daily, h = o.hourly;
  const days = d.time.map((date, i) => {
    // Four parts of the day: night, morning, afternoon, evening.
    const blocks = [[0, 6], [6, 12], [12, 18], [18, 24]].map(([a, b]) => {
      const idx = h.time.map((t, j) => [t, j]).filter(([t]) => t.startsWith(date) && +t.slice(11, 13) >= a && +t.slice(11, 13) < b).map(x => x[1]);
      const pick = k => idx.map(j => h[k][j]).filter(v => v != null);
      const codes = pick('weather_code');
      return {
        hours: `${a}-${b}`, temp: pick('temperature_2m').map(Math.round).join('/'),
        rain_mm: +pick('precipitation').reduce((x, y) => x + y, 0).toFixed(1),
        worst_code: codes.length ? Math.max(...codes) : null,
        cloud: Math.round(pick('cloud_cover').reduce((x, y) => x + y, 0) / Math.max(1, idx.length)),
        gust_max: Math.round(Math.max(0, ...pick('wind_gusts_10m'))),
        humidity: Math.round(pick('relative_humidity_2m').reduce((x, y) => x + y, 0) / Math.max(1, idx.length)),
      };
    });
    return {
      date, code: d.weather_code[i], max: d.temperature_2m_max[i], min: d.temperature_2m_min[i], feels_min: d.apparent_temperature_min[i],
      rain_mm: d.precipitation_sum[i], rain_hours: d.precipitation_hours[i], rain_chance: d.precipitation_probability_max[i],
      snow_cm: d.snowfall_sum[i], wind_max: d.wind_speed_10m_max[i], gust_max: d.wind_gusts_10m_max[i],
      wind_from_deg: d.wind_direction_10m_dominant[i], uv: d.uv_index_max[i], parts: blocks,
    };
  });
  // A fourth day only when it brings a strong change.
  const a = days[2] || {}, b = days[3] || {};
  const day4 = !!b.date && (Math.abs((b.max ?? 0) - (a.max ?? 0)) >= 6 || (b.rain_mm ?? 0) >= 10 || (b.snow_cm ?? 0) >= 0.5 ||
    (b.gust_max ?? 0) >= 60 || [95, 96, 99].includes(b.code));
  return { days: days.slice(0, day4 ? 4 : 3), day4 };
}

const STYLE = 'v4';   // a new writing style writes the day's analysis again, once per place

function analysisPrompt(data, name) {
  const n = data.days.length;
  return `You write the daily weather note in a weather app for families in Jordan. Write like a warm, friendly local weather presenter talking to neighbours: someone who knows the weather well but speaks simply.
Place: ${name || 'the chosen place'}. Write about exactly ${n} days: today${n > 1 ? ', tomorrow' : ''}${n > 2 ? ', the day after' : ''}${n > 3 ? ', and a fourth day, included because a big change is coming that day' : ''}.
Use only the forecast data below (temperatures in °C, rain in mm, wind in km/h, WMO weather codes: 0 clear, 1-3 partly cloudy to overcast, 45/48 fog, 51-57 drizzle, 61-67 rain, 71-77 snow, 80-82 showers, 85-86 snow showers, 95-99 thunderstorms). Never invent weather that is not in the data.
How to write:
- Arabic: write in easy, friendly Jordanian Arabic, the light "white" dialect people use with each other in Amman (for example: الجو بارد، خذ جاكيتك معك؛ الصبح برد والظهر بيدفى شوي؛ بالليل بتنزل الحرارة كثير؛ يوم حلو للمشي؛ انتبهوا عالطرق). Keep it clear for every Arab reader: no heavy slang, no rude words, and spell words normally.
- English: friendly, natural everyday English, like a local presenter chatting.
- Give the full detail, told simply: how the sky changes through the day (clear, scattered or thick cloud, fog), the high and the low, how cold or warm it feels (the feels-like temperature when it differs), the wind direction in words (شرقية، غربية...) with its speed and the strongest gusts, the chance of rain or snow with when and how much, humidity when it matters, and how sure the forecast is. Round the numbers.
- Say how the morning, the afternoon and the evening will feel, what it means for plans (school run, work, going out, a walk, laundry, driving at night), and anything to watch for on the roads or outdoors.
- End each day with one or two short, friendly tips (what to wear, umbrella, good time for a walk, take care on the roads, keep the heater ready).
- Warm and light, never dramatic, no exaggeration, no emoji.
- About 90-130 words per day, in short sentences.
Start each day on its own line with its name and a colon (Arabic: اليوم، بكرا، then the weekday name; English: Today, Tomorrow, then the weekday). Plain text, no markdown, no bullets.
Return JSON with "ar": the note in the friendly Jordanian Arabic described above, and "en": the same note in friendly, plain English.
Data:
${JSON.stringify(data.days)}`;
}

async function gemini(env, prompt) {
  let last = '';
  for (const model of MODELS) {
    const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'x-goog-api-key': env.GEMINI_API_KEY },
      body: JSON.stringify({
        contents: [{ role: 'user', parts: [{ text: prompt }] }],
        generationConfig: {
          responseMimeType: 'application/json',
          responseSchema: { type: 'OBJECT', properties: { ar: { type: 'STRING' }, en: { type: 'STRING' } }, required: ['ar', 'en'] },
        },
      }),
    });
    if (!r.ok) { last = model + ' ' + r.status; continue; }
    const o = await r.json();
    const text = (((o.candidates || [])[0] || {}).content || {}).parts?.map(p => p.text || '').join('') || '';
    const u = o.usageMetadata || {};
    const tin = u.promptTokenCount || 0, tout = (u.candidatesTokenCount || 0) + (u.thoughtsTokenCount || 0);
    const [pi, po] = PRICE[model] || [1.5, 7.5];
    const cost = tin || tout ? (tin * pi + tout * po) / 1e6 : 0.06;   // no counts: assume a high figure
    const monthKey = 'anspend:' + new Date().toISOString().slice(0, 7);
    const spent = +(await env.SUBS.get(monthKey) || 0) + cost;
    await env.SUBS.put(monthKey, spent.toFixed(4), { expirationTtl: 40 * 86400 });
    try { await note(env, { at: new Date().toISOString(), what: 'analysis', model, in: tin, out: tout, cost: +cost.toFixed(4), month: +spent.toFixed(3) }); } catch (_) { }
    try { const j = JSON.parse(text); if (j.ar && j.en) return { ar: String(j.ar), en: String(j.en), model }; } catch (_) { }
    last = model + ' bad answer';
  }
  throw new Error('gemini ' + last);
}

// ---------- One phone ----------
async function checkOne(env, s, maps) {
  const ar = s.lang === 'ar', t = (a, e) => ar ? a : e;
  const now = Math.floor(Date.now() / 1000);
  const where = s.name || t('مكانك', 'your place');
  const out = [];
  const local = parts(now, s.tz);
  const morningDue = s.morning > 0 && local.hour >= s.morning && local.hour < 11 && s.lastMorning !== local.day;
  const dropDue = s.drop > 0 && local.hour >= 17 && local.hour < 23 && s.lastDrop !== local.day;
  const daily = s.frost || s.snow || s.wind || s.fog;
  if (s.rain || morningDue || dropDue || daily) {
    const f = await forecast(s);
    if (s.rain) {
      const ahead = f.quarters.filter(q => q.t + 900 > now).slice(0, 5);
      if (ahead.length) {
        const wetNow = f.now > 0.05 || ahead[0].p >= WET;
        const i = ahead.findIndex(q => q.p >= WET);
        if (!wetNow && i >= 0 && ahead[i].t - now <= 3600 && now - (s.lastRain || 0) > 3 * 3600) {
          const min = Math.max(5, Math.round((ahead[i].t - now) / 300) * 5);
          out.push({ title: t(`مطر قريب في ${where}`, `Rain soon in ${where}`), body: t(`يبدأ المطر بعد نحو ${min} دقيقة.`, `Rain starts in about ${min} minutes.`), tag: 'rain' });
          s.lastRain = now;
        }
      }
    }
    if (morningDue) {
      const d = f.day, deg = v => Math.round(s.fahr ? v * 9 / 5 + 32 : v) + '°';
      const wet = d.prob >= 40 || d.sum >= 1;
      out.push({
        title: t(`صباح الخير، طقس اليوم في ${where}`, `Good morning: today in ${where}`),
        body: t(`العظمى ${deg(d.max)} والصغرى ${deg(d.min)}، واحتمال المطر ${d.prob}%.`, `High ${deg(d.max)}, low ${deg(d.min)}, ${d.prob}% chance of rain.`) +
          (wet ? t(' خذ المظلة اليوم.', ' Take an umbrella today.') : ''),
        tag: 'morning',
      });
      s.lastMorning = local.day;
    }
    if (dropDue && f.next) {
      const deg = v => Math.round(s.fahr ? v * 9 / 5 + 32 : v) + '°';
      const shown = v => s.fahr ? v * 9 / 5 + 32 : v;
      if (f.day.max - f.next.max >= s.drop) {
        const by = Math.round(shown(f.day.max) - shown(f.next.max));
        out.push({
          title: t(`هبوط كبير في الحرارة غداً في ${where}`, `Big temperature drop tomorrow in ${where}`),
          body: t(`العظمى غداً ${deg(f.next.max)} بعد ${deg(f.day.max)} اليوم، أي أبرد بـ${by} درجات. والصغرى ${deg(f.next.min)}.`,
            `Tomorrow's high is ${deg(f.next.max)} after ${deg(f.day.max)} today, ${by} degrees colder. Low ${deg(f.next.min)}.`),
          tag: 'drop',
        });
      }
      s.lastDrop = local.day;
    }
    if (daily) await dayAlerts(s, f, now, local, where, t, out);
  }
  if (s.pink) await pink(s, maps, now, where, t, out);
  // One check message after a fix to the service, so its answer from the push service shows in the log.
  if ((s.checked || 0) < 2) {
    out.push({ title: t('سُحُب', 'Sohob'), body: t('إشعار تجربة: الإشعارات تعمل على هذا الهاتف.', 'Test: notifications work on this phone.'), tag: 'test' });
    s.checked = 2;
  }
  for (const msg of out) {
    const r = await send(env, s.sub, msg);
    if (msg.tag === 'test') await note(env, { at: new Date().toISOString(), what: 'check', host: new URL(s.sub.endpoint).hostname, status: r });
    if (r === 404 || r === 410) return true;
  }
  return false;
}

async function forecast(s) {
  const u = `https://api.open-meteo.com/v1/forecast?latitude=${s.lat}&longitude=${s.lon}&current=precipitation` +
    '&minutely_15=precipitation&forecast_minutely_15=8&past_minutely_15=1' +
    '&hourly=weather_code&forecast_hours=48' +
    '&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,snowfall_sum,wind_gusts_10m_max' +
    '&forecast_days=4&timezone=auto&timeformat=unixtime&wind_speed_unit=kmh';
  const r = await fetch(u);
  if (!r.ok) throw new Error('forecast ' + r.status);
  const o = await r.json();
  const m = o.minutely_15 || { time: [], precipitation: [] };
  return {
    now: (o.current && o.current.precipitation) || 0,
    quarters: m.time.map((t, i) => ({ t, p: m.precipitation[i] || 0 })),
    day: { max: o.daily.temperature_2m_max[0], min: o.daily.temperature_2m_min[0], prob: o.daily.precipitation_probability_max[0] || 0, sum: o.daily.precipitation_sum[0] || 0 },
    next: o.daily.temperature_2m_max.length > 1 ? { max: o.daily.temperature_2m_max[1], min: o.daily.temperature_2m_min[1] } : null,
    days: o.daily.time.map((t, i) => ({ t, min: o.daily.temperature_2m_min[i], snow: o.daily.snowfall_sum[i] || 0, gust: o.daily.wind_gusts_10m_max[i] })),
    hours: (o.hourly ? o.hourly.time : []).map((t, i) => ({ t, code: o.hourly.weather_code[i] })),
  };
}

// ---------- Frost, snow, strong wind, dust and morning fog: each once for the day it is about ----------
async function dayAlerts(s, f, now, local, where, t, out) {
  const loc = s.lang === 'en' ? 'en-GB' : 'ar-u-nu-latn';
  const day = sec => parts(sec, s.tz, loc).day;
  const today = local.day;
  const sent = Object.fromEntries(Object.entries(s.sent || {}).filter(([k]) => k.split('|')[1] >= today));
  const once = (kind, d, title, body) => { const k = kind + '|' + d; if (sent[k]) return; sent[k] = 1; out.push({ title, body, tag: kind }); };
  const word = sec => { const d = day(sec); return d === today ? t('اليوم', 'today') : d === day(now + 86400) ? t('غداً', 'tomorrow') : t('يوم ', 'on ') + parts(sec, s.tz, loc).weekday; };
  const deg = v => Math.round(s.fahr ? v * 9 / 5 + 32 : v) + '°';
  const h = local.hour, evening = h >= 17 && h <= 22, days = f.days;
  // Days from Open-Meteo start at local midnight; take midday so the date is right in any zone.
  const mid = d => d.t + 12 * 3600;
  if (s.frost && evening && days[1] && days[1].min <= 2) {
    once('frost', day(mid(days[1])), t(`صقيع محتمل الليلة في ${where}`, `Frost likely tonight in ${where}`),
      t(`الصغرى ${deg(days[1].min)} قرب الفجر. غطِّ زجاج السيارة واحمِ أنابيب الماء المكشوفة.`, `Low of ${deg(days[1].min)} near dawn. Cover the car's windscreen and protect exposed water pipes.`));
  }
  if (s.snow) {
    const d = days.slice(0, 4).find(x => x.snow >= 0.2 && day(mid(x)) >= today);
    if (d) once('snow', day(mid(d)), t(`ثلج متوقع ${word(mid(d))} في ${where}`, `Snow expected ${word(mid(d))} in ${where}`),
      t(`يتوقع تراكم نحو ${d.snow.toFixed(1)} سم، والصغرى ${deg(d.min)}.`, `About ${d.snow.toFixed(1)} cm may settle; low ${deg(d.min)}.`));
  }
  if (s.wind) {
    const idx = [h >= 6 && h <= 19 ? 0 : -1, evening ? 1 : -1].filter(i => i >= 0 && days[i] && days[i].gust >= 50);
    if (idx.length) {
      const d = days[idx[0]];
      once('wind', day(mid(d)), t(`رياح قوية ${word(mid(d))} في ${where}`, `Strong wind ${word(mid(d))} in ${where}`),
        t(`هبات تصل إلى ${Math.round(d.gust)} كم في الساعة. ثبّت ما قد يطير على الشرفة والسطح.`, `Gusts up to ${Math.round(d.gust)} km/h. Secure anything loose on the balcony or roof.`));
    }
    try {
      const r = await fetch(`https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${s.lat}&longitude=${s.lon}&hourly=dust&forecast_hours=36&timezone=auto&timeformat=unixtime`);
      if (r.ok) {
        const o = (await r.json()).hourly;
        const i = o.time.findIndex((x, k) => x >= now && o.dust[k] >= 500);
        if (i >= 0) {
          const x = o.time[i];
          once('dust', day(x), t(`غبار كثيف متوقع ${word(x)} في ${where}`, `Heavy dust expected ${word(x)} in ${where}`),
            t(`من نحو الساعة ${parts(x, s.tz, loc).clock}. أغلق النوافذ، وخفّف الخروج إن كان الغبار يزعجك.`, `From about ${parts(x, s.tz, loc).clock}. Keep windows shut, and limit time outside if dust bothers you.`));
        }
      }
    } catch (_) { }
  }
  if (s.fog && (evening || (h >= 4 && h <= 8))) {
    const target = evening ? day(now + 86400) : today;
    const hr = f.hours.find(x => x.t >= now && day(x.t) === target && (x.code === 45 || x.code === 48) && (() => { const k = parts(x.t, s.tz).hour; return k >= 5 && k <= 9; })());
    if (hr) once('fog', target, t(evening ? `ضباب متوقع صباح الغد في ${where}` : `ضباب هذا الصباح في ${where}`, evening ? `Fog expected tomorrow morning in ${where}` : `Fog this morning in ${where}`),
      t(`من نحو الساعة ${parts(hr.t, s.tz, loc).clock}. انتبه عند القيادة وخفّف السرعة.`, `From about ${parts(hr.t, s.tz, loc).clock}. Take care and slow down when driving.`));
  }
  s.sent = sent;
}

// ---------- The pink band ----------
const merc = lat => Math.log(Math.tan(Math.PI / 4 + lat * Math.PI / 360));

async function loadMap(maps, res) {
  if (maps[res] !== undefined) return maps[res];
  maps[res] = null;
  const r = await fetch(DATA + res + '/meta.json', { cf: { cacheTtl: 300 } });
  if (!r.ok) return null;
  const meta = await r.json();
  if (!meta.files || !meta.files.precip_bin) return null;
  maps[res] = { meta, bin: null };
  return maps[res];
}

function rate(meta, code) {
  const c = meta.codes.precip;
  if (!code) return 0;
  const f = code < 128 ? (code - 1) / 126 : (code - 128) / 127;
  return f * f * c.top;
}

async function pink(s, maps, now, where, t, out) {
  if (s.lon < 24 || s.lon > 50 || s.lat < 14 || s.lat > 42) return;
  const m = await loadMap(maps, s.res || '0p1');
  if (!m) return;
  const { meta } = m;
  const times = meta.times, step = times.length > 1 ? times[1] - times[0] : 10800;
  const loc = s.lang === 'en' ? 'en-GB' : 'ar-u-nu-latn';
  const window = at => {
    const a = parts(at - step, s.tz, loc), b = parts(at, s.tz, loc), today = parts(now, s.tz), tom = parts(now + 86400, s.tz);
    const day = a.day === today.day ? t('اليوم', 'today') : a.day === tom.day ? t('غداً', 'tomorrow') : t('يوم ', 'on ') + a.weekday;
    return t(`${day} بين ${a.clock} و${b.clock}`, `${day} between ${a.clock} and ${b.clock}`);
  };
  if (meta.built !== s.pinkBuilt) {
    if (!m.bin) {
      const r = await fetch(DATA + (s.res || '0p1') + '/' + meta.files.precip_bin + '?' + encodeURIComponent(meta.built));
      if (!r.ok) return;
      m.bin = new Uint8Array(await r.arrayBuffer());
    }
    const { nx, ny } = meta, y0 = merc(meta.lat0), y1 = merc(meta.lat1);
    const cell = (lon, lat) => {
      const i = Math.round((lon - meta.lon0) / (meta.lon1 - meta.lon0) * (nx - 1));
      const j = Math.round((y0 - merc(lat)) / (y0 - y1) * (ny - 1));
      return i >= 0 && i < nx && j >= 0 && j < ny ? j * nx + i : -1;
    };
    const d = 0.08;
    const spots = [[0, 0], [d, 0], [-d, 0], [0, d], [0, -d]].map(([dx, dy]) => cell(s.lon + dx, s.lat + dy)).filter(c => c >= 0);
    let at = 0;
    for (let k = 0; k < times.length && !at; k++) {
      if (times[k] <= now) continue;
      const v = Math.max(0, ...spots.map(c => rate(meta, m.bin[k * nx * ny + c])));
      if (v >= PINK) at = times[k];
    }
    const old = s.pinkAt || 0;
    if (!at && old) {
      if (old - step > now) out.push({ title: t(`لم تعد المنطقة الزهرية متوقعة فوق ${where}`, `Pink band no longer expected over ${where}`), body: t(`آخر تحديث للخريطة لا يُظهر مطراً بهذه الشدة فوق ${where} في الأيام القادمة.`, `The latest map update shows no rain this heavy over ${where} in the coming days.`), tag: 'pink' });
      s.pinkAt = 0; s.pinkSoon = 0;
    } else if (at && (!old || old <= now)) {
      out.push({ title: t(`المنطقة الزهرية قادمة إلى ${where}`, `Pink band coming to ${where}`), body: t(`تتوقع الخريطة مطراً متوسطاً أو أغزر (4 ملم في الساعة فأكثر) فوق ${where} ${window(at)}.`, `The map forecasts moderate or heavier rain (4 mm an hour or more) over ${where} ${window(at)}.`), tag: 'pink' });
      s.pinkAt = at; s.pinkSoon = at - step - now <= 3 * 3600 ? at : 0;
    } else if (at && Math.abs(at - old) >= step) {
      const sooner = at < old;
      out.push({ title: t(sooner ? `المنطقة الزهرية صارت أقرب إلى ${where}` : `تأخّر وصول المنطقة الزهرية إلى ${where}`, sooner ? `Pink band now sooner over ${where}` : `Pink band now later over ${where}`), body: t(`صار موعدها ${window(at)}، بدل ${window(old)}.`, `It is now due ${window(at)}, instead of ${window(old)}.`), tag: 'pink' });
      s.pinkAt = at; s.pinkSoon = at - step - now <= 3 * 3600 ? at : 0;
    }
    s.pinkBuilt = meta.built;
  }
  const a = s.pinkAt || 0;
  if (a > now && a - step - now <= 3 * 3600 && s.pinkSoon !== a) {
    out.push({ title: t(`المنطقة الزهرية تقترب من ${where}`, `Pink band close to ${where}`), body: t(`مطر متوسط أو أغزر متوقع ${window(a)}.`, `Moderate or heavier rain is due ${window(a)}.`), tag: 'pink' });
    s.pinkSoon = a;
  }
}

// Day, hour, clock text and weekday in the phone's own time zone.
function parts(sec, tz, loc = 'ar-u-nu-latn') {
  const d = new Date(sec * 1000);
  const get = (o, loc = 'en-CA') => new Intl.DateTimeFormat(loc, { timeZone: tz, ...o }).format(d);
  return {
    day: get({ year: 'numeric', month: '2-digit', day: '2-digit' }),
    hour: +get({ hour: 'numeric', hourCycle: 'h23' }),
    clock: get({ hour: 'numeric', hour12: true }, loc),
    weekday: get({ weekday: 'long' }, loc),
  };
}

// ---------- Web push: VAPID (RFC 8292) and message encryption (RFC 8291) ----------
const enc = new TextEncoder();
const b64u = buf => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const unb64u = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)), c => c.charCodeAt(0));
const concat = (...a) => { const o = new Uint8Array(a.reduce((n, x) => n + x.length, 0)); let i = 0; for (const x of a) { o.set(x, i); i += x.length; } return o; };

async function hash(s) {
  const h = new Uint8Array(await crypto.subtle.digest('SHA-256', enc.encode(s)));
  return [...h.slice(0, 16)].map(b => b.toString(16).padStart(2, '0')).join('');
}

async function vapid(env) {
  let v = await env.SUBS.get('vapid', 'json');
  if (!v) {
    const k = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign', 'verify']);
    v = { jwk: await crypto.subtle.exportKey('jwk', k.privateKey), pub: b64u(await crypto.subtle.exportKey('raw', k.publicKey)) };
    await env.SUBS.put('vapid', JSON.stringify(v));
  }
  return v;
}

async function jwt(env, audience) {
  const v = await vapid(env);
  const key = await crypto.subtle.importKey('jwk', v.jwk, { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign']);
  const head = b64u(enc.encode(JSON.stringify({ typ: 'JWT', alg: 'ES256' })));
  const body = b64u(enc.encode(JSON.stringify({ aud: audience, exp: Math.floor(Date.now() / 1000) + 12 * 3600, sub: SITE })));
  const sig = await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, enc.encode(head + '.' + body));
  return { token: head + '.' + body + '.' + b64u(sig), pub: v.pub };
}

async function hkdf(salt, ikm, info, bytes) {
  const k = await crypto.subtle.importKey('raw', ikm, 'HKDF', false, ['deriveBits']);
  return new Uint8Array(await crypto.subtle.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt, info }, k, bytes * 8));
}

export async function encrypt(sub, text) {
  const uaPub = unb64u(sub.keys.p256dh), auth = unb64u(sub.keys.auth);
  const as = await crypto.subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']);
  const asPub = new Uint8Array(await crypto.subtle.exportKey('raw', as.publicKey));
  const ua = await crypto.subtle.importKey('raw', uaPub, { name: 'ECDH', namedCurve: 'P-256' }, false, []);
  const secret = new Uint8Array(await crypto.subtle.deriveBits({ name: 'ECDH', public: ua }, as.privateKey, 256));
  const ikm = await hkdf(auth, secret, concat(enc.encode('WebPush: info\0'), uaPub, asPub), 32);
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const cek = await hkdf(salt, ikm, enc.encode('Content-Encoding: aes128gcm\0'), 16);
  const nonce = await hkdf(salt, ikm, enc.encode('Content-Encoding: nonce\0'), 12);
  const key = await crypto.subtle.importKey('raw', cek, 'AES-GCM', false, ['encrypt']);
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce }, key, concat(enc.encode(text), new Uint8Array([2]))));
  const head = new Uint8Array(21 + asPub.length);
  head.set(salt, 0); new DataView(head.buffer).setUint32(16, 4096); head[20] = asPub.length; head.set(asPub, 21);
  return concat(head, ct);
}

async function send(env, sub, msg) {
  const u = new URL(sub.endpoint);
  const { token, pub } = await jwt(env, u.origin);
  const r = await fetch(sub.endpoint, {
    method: 'POST',
    headers: {
      Authorization: `vapid t=${token}, k=${pub}`, TTL: '21600', Urgency: msg.tag === 'morning' ? 'normal' : 'high',
      'Content-Encoding': 'aes128gcm', 'Content-Type': 'application/octet-stream',
    },
    body: await encrypt(sub, JSON.stringify({ ...msg, url: SITE })),
  });
  if (r.status >= 300) await note(env, { at: new Date().toISOString(), what: 'send ' + (msg.tag || ''), host: u.hostname, status: r.status, reason: (await r.text().catch(() => '')).slice(0, 200) });
  return r.status;
}

// A short log of the last 20 events, kept in KV; it holds no push addresses or places.
async function note(env, e) {
  try {
    const log = (await env.SUBS.get('log', 'json')) || [];
    log.unshift(e);
    await env.SUBS.put('log', JSON.stringify(log.slice(0, 20)));
  } catch (_) { }
}
