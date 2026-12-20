// Video fluido: la camera è mossa fotogramma per fotogramma (renderer software lento), poi ffmpeg a 30 fps.
const { chromium } = require('playwright');
const fs = require('fs'), path = require('path');
const FPS = 30;
(async () => {
  const b = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  const p = await b.newPage({ viewport: { width: 405, height: 720 }, deviceScaleFactor: 2 });
  const srv = require('http').createServer((req, res) => {
    const f = path.join(__dirname, decodeURIComponent(req.url.split('?')[0]));
    fs.readFile(f, (e, d) => { if (e) { res.writeHead(404); res.end(); return; } res.end(d); });
  }).listen(8765);
  await p.goto('http://localhost:8765/index.html?mode=parked&video=1');
  await p.waitForFunction(() => document.title === 'ready', null, { timeout: 120000 });
  const me = [12.4672, 41.9002], car = [12.465429, 41.901107], close = [12.46536, 41.90101];
  const K = [ // [secondi, centro, zoom, pitch, bearing, iconSize auto]
    [0.0, me, 16.8, 55, 20, 0.0],
    [0.8, me, 16.8, 55, 20, 0.0],
    [4.0, car, 18.1, 60, -25, 0.0],
    [4.7, car, 18.1, 60, -25, 1.0, 'pop'],
    [5.5, car, 18.1, 60, -25, 1.0],
    [9.0, car, 18.25, 60, 40, 1.0],
    [12.2, close, 19.1, 62, 160, 1.0],
    [14.6, close, 19.15, 62, 172, 1.0],
  ];
  const ease = t => t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
  const back = t => { const s = 1.70158; return 1 + (s + 1) * Math.pow(t - 1, 3) + s * Math.pow(t - 1, 2); };
  fs.rmSync(path.join(__dirname, 'frames'), { recursive: true, force: true });
  fs.mkdirSync(path.join(__dirname, 'frames'));
  const total = Math.round(K[K.length - 1][0] * FPS);
  for (let f = 0; f <= total; f++) {
    const t = f / FPS;
    let i = K.findIndex((k, j) => j < K.length - 1 && t >= k[0] && t <= K[j + 1][0]); if (i < 0) i = K.length - 2;
    const a = K[i], z = K[i + 1], u = Math.min(1, (t - a[0]) / (z[0] - a[0]));
    const e = ease(u), lerp = (x, y, k) => x + (y - x) * k;
    // zoom con leggera "uscita" durante i voli lunghi, come flyTo
    const hop = (a[1] !== z[1]) ? -0.6 * Math.sin(Math.PI * u) : 0;
    const cam = {
      center: [lerp(a[1][0], z[1][0], e), lerp(a[1][1], z[1][1], e)],
      zoom: lerp(a[2], z[2], e) + hop, pitch: lerp(a[3], z[3], e), bearing: lerp(a[4], z[4], e),
      size: z[6] === 'pop' ? 0.3 + 0.7 * back(u) : lerp(a[5], z[5], u),
    };
    await p.evaluate(c => new Promise(done => {
      map.jumpTo(c);
      map.setLayoutProperty('car', 'icon-size', Math.max(0.001, c.size));
      map.setLayoutProperty('bay', 'icon-size', Math.max(0.001, Math.min(1, c.size * 1.2)));
      map.setLayoutProperty('sign', 'icon-size', Math.max(0.001, Math.min(1, c.size)));
      const fin = () => requestAnimationFrame(() => requestAnimationFrame(done));
      if (map.areTilesLoaded()) map.once('render', fin); else map.once('idle', fin);
      map.triggerRepaint();
      setTimeout(done, 4000);
    }), cam);
    await p.screenshot({ path: path.join(__dirname, 'frames', String(f).padStart(4, '0') + '.png') });
  }
  srv.close(); await b.close();
})();
