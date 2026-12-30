// Sahab: a short video of the map as it plays, to send on WhatsApp or any other app.
// The map is drawn again, frame by frame, onto a canvas that is recorded. Map pictures are
// copied with permission to read them; a layer whose site refuses that is left out of the video.

const VIDEO_SECONDS = 8, VIDEO_FPS = 30, VIDEO_WIDTH = 720;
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
  const pad = 14 * s / 1.5, fs = Math.round(15 * s / 1.5);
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
    // From now over the next two days for a forecast; the whole loop for radar or satellite.
    let a, b;
    if (md.kind === 'grid') { a = nowPos(g); b = Math.min(g.times.length - 1, a + 48 * 3600 / gStep(g)); if (b - a < 2) a = Math.max(0, b - 16); }
    else { a = 0; b = fr.length - 1; }
    pos = a; show(); await drawVideoFrame(x, W, H, box, s);
    const stream = cv.captureStream(VIDEO_FPS);
    const rec = new MediaRecorder(stream, { mimeType: mime, videoBitsPerSecond: 4_000_000 });
    const parts = []; rec.ondataavailable = e => e.data.size && parts.push(e.data);
    const stopped = new Promise(r => rec.onstop = r);
    rec.start(500);
    const n = VIDEO_SECONDS * VIDEO_FPS, t0 = performance.now();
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
    dialog(`<h3>${esc(S.videoReady)}</h3><video src="${url}" autoplay muted loop playsinline style="width:100%;border-radius:16px;background:#000"></video>` +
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

// TEMP: show script errors on the map note while testing the video.
window.addEventListener('error', e => { const n = document.getElementById('mnote'); if (n) n.textContent = 'ERR ' + e.message + ' @' + (e.filename || '').split('/').pop() + ':' + e.lineno; });
window.addEventListener('unhandledrejection', e => { const n = document.getElementById('mnote'); if (n) n.textContent = 'REJ ' + (e.reason && e.reason.message || e.reason); });
