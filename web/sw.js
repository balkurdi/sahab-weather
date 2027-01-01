// Sahab's offline helper: keeps the page's own files and fonts on the phone, so the page opens
// at once and without internet. Weather, radar and map tiles always come from the network.
const CACHE = 'sahab-v16';
const SHELL = ['./', 'index.html', 'style.css', 'app.js', 'i18n.js', 'lib/leaflet.js', 'lib/leaflet.css',
  'manifest.webmanifest', 'icon-180.png', 'icon-192.png', 'icon-512.png'];
const FONTS = ['fonts.googleapis.com', 'fonts.gstatic.com'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(SHELL.map(u => new Request(u, { cache: 'reload' })))).then(() => self.skipWaiting()));
});

self.addEventListener('activate', e => {
  e.waitUntil(caches.keys()
    .then(keys => Promise.all(keys.filter(k => k.startsWith('sahab-') && k !== CACHE).map(k => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  const own = url.origin === self.location.origin && url.pathname.startsWith(new URL('./', self.location).pathname);
  if (!own && !FONTS.includes(url.hostname)) return;
  if (own && url.pathname.endsWith('/sw.js')) return;
  // The wide map's data changes every three hours: the network first, the saved copy without internet.
  if (own && url.pathname.includes('/data/')) {
    e.respondWith(caches.open(CACHE).then(c => fetch(req).then(r => { if (r.ok) c.put(req, r.clone()); return r; })
      .catch(() => c.match(req, { ignoreSearch: true }).then(hit => hit || Response.error()))));
    return;
  }
  // The saved copy answers at once; a fresh copy is fetched behind it for next time.
  e.respondWith(caches.open(CACHE).then(async c => {
    const hit = await c.match(req, { ignoreSearch: own });
    // GitHub Pages lets browsers keep files for 10 minutes; ask it whether each one changed.
    const fresh = (own ? fetch(req.url, { cache: 'no-cache', credentials: 'same-origin' }) : fetch(req)).then(r => { if (r && (r.ok || r.type === 'opaque')) c.put(req, r.clone()); return r; }).catch(() => null);
    if (hit) { e.waitUntil(fresh); return hit; }
    return (await fresh) || (req.mode === 'navigate' ? c.match('index.html') : Response.error());
  }));
});

// Alerts from the Sahab service: rain soon, the morning summary and the pink band.
self.addEventListener('push', e => {
  let m = {};
  try { m = e.data ? e.data.json() : {}; } catch (_) { m = { body: e.data ? e.data.text() : '' }; }
  e.waitUntil(self.registration.showNotification(m.title || 'سُحُب', {
    body: m.body || '', tag: m.tag || 'sahab', icon: 'icon-192.png', badge: 'icon-192.png', data: { url: m.url || './' },
  }));
});

self.addEventListener('notificationclick', e => {
  e.notification.close();
  const url = new URL((e.notification.data && e.notification.data.url) || './', self.location).href;
  e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(list => {
    const open = list.find(c => c.url.startsWith(new URL('./', self.location).href));
    return open ? open.focus() : self.clients.openWindow(url);
  }));
});
