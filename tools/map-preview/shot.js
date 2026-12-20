const { chromium } = require('playwright');
(async () => {
  const b = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  const p = await b.newPage({ viewport: { width: 393, height: 560 }, deviceScaleFactor: 2 });
  p.on('console', m => { if (m.type() === 'error') console.log('console:', m.text()); });
  const srv = require('http').createServer((req, res) => {
    const f = require('path').join(__dirname, decodeURIComponent(req.url.split('?')[0]));
    require('fs').readFile(f, (e, d) => { if (e) { res.writeHead(404); res.end(); return; } res.end(d); });
  }).listen(8765);
  for (const [q, out] of [['mode=parked', 'parked.png'], ['mode=drive&h=45', 'drive.png'], ['mode=parked&dark=1', 'parked-dark.png'], ['mode=street', 'street.png']]) {
    await p.goto('http://localhost:8765/index.html?' + q);
    await p.waitForFunction(() => document.title === 'ready', null, { timeout: 90000 }).catch(e => console.log('timeout', q));
    await p.waitForTimeout(1500);
    await p.screenshot({ path: out });
  }
  srv.close(); await b.close();
})();
