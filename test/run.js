const http = require('http');
const fs = require('fs');
const path = require('path');
const puppeteer = require('puppeteer');

const ROOT = path.join(__dirname, '..', 'app');
const PORT = 8099;
const ROOM = '482913';

const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.png': 'image/png' };

const server = http.createServer((req, res) => {
  let p = decodeURIComponent(req.url.split('?')[0]);
  if (p === '/') p = '/index.html';
  const f = path.join(ROOT, p);
  fs.readFile(f, (err, buf) => {
    if (err) { res.writeHead(404); res.end('not found'); return; }
    res.writeHead(200, { 'Content-Type': MIME[path.extname(f)] || 'application/octet-stream' });
    res.end(buf);
  });
});

(async () => {
  await new Promise(r => server.listen(PORT, '127.0.0.1', r));
  const browser = await puppeteer.launch({
    headless: 'new',
    args: [
      '--no-sandbox', '--disable-setuid-sandbox',
      '--autoplay-policy=no-user-gesture-required',
      '--use-fake-ui-for-media-stream',
      '--disable-web-security',
      '--window-size=1600,1000'
    ]
  });
  const log = [];
  const attach = (page, tag) => {
    page.on('console', m => log.push(`[${tag}:${m.type()}] ${m.text()}`));
    page.on('pageerror', e => log.push(`[${tag}:pageerror] ${e.message}`));
    page.on('requestfailed', r => log.push(`[${tag}:reqfail] ${r.url()} ${r.failure() && r.failure().errorText}`));
  };

  const carPage = await browser.newPage();
  await carPage.setViewport({ width: 1440, height: 810 });
  attach(carPage, 'car');

  const sendPage = await browser.newPage();
  await sendPage.setViewport({ width: 420, height: 900 });
  attach(sendPage, 'send');

  const base = `http://127.0.0.1:${PORT}/index.html`;

  await carPage.goto(`${base}#/car?room=${ROOM}`, { waitUntil: 'load' });
  await carPage.waitForFunction(() => /等待手机接入/.test(document.querySelector('#carChipText').textContent), { timeout: 25000, polling: 120 })
    .then(() => console.log('OK  car signaling ready'))
    .catch(() => console.log('FAIL car signaling'));

  await sendPage.goto(`${base}#/send?room=${ROOM}`, { waitUntil: 'load' });
  await sendPage.waitForFunction(() => /车机在线/.test(document.querySelector('#carPresenceText').textContent), { timeout: 25000, polling: 120 })
    .then(() => console.log('OK  sender sees car presence'))
    .catch(() => console.log('FAIL sender presence'));

  // 用演示画面（canvas.captureStream）真实走一遍 WebRTC
  await sendPage.click('#btnDemo');
  await new Promise(r => setTimeout(r, 12000));

  const carState = await carPage.evaluate(() => {
    const v = document.querySelector('#carVid');
    return {
      playerOn: document.querySelector('#carPlayer').classList.contains('on'),
      readyState: v.readyState, videoWidth: v.videoWidth, videoHeight: v.videoHeight,
      paused: v.paused, stat: document.querySelector('#carStat').textContent,
      live: document.querySelector('#carLiveText').textContent,
      chip: document.querySelector('#carChipText').textContent
    };
  });
  const sendState = await sendPage.evaluate(() => ({
    conn: window.LiCast.sender.pc && window.LiCast.sender.pc.connectionState,
    bit: document.querySelector('#sBit').textContent,
    fps: document.querySelector('#sFps').textContent,
    res: document.querySelector('#sRes').textContent,
    rtt: document.querySelector('#sRtt').textContent
  }));

  console.log('CAR  ', JSON.stringify(carState));
  console.log('SEND ', JSON.stringify(sendState));

  await carPage.screenshot({ path: path.join(__dirname, '..', 'out', 'car_playing.png') });
  await sendPage.screenshot({ path: path.join(__dirname, '..', 'out', 'sender_playing.png'), fullPage: true });

  // 断开后车机端表现
  await sendPage.click('#btnDemo');
  await new Promise(r => setTimeout(r, 2500));
  const afterStop = await carPage.evaluate(() => ({
    drop: document.querySelector('#carDrop').classList.contains('on'),
    chip: document.querySelector('#carChipText').textContent
  }));
  console.log('AFTER-STOP', JSON.stringify(afterStop));

  // 等待页截图
  await carPage.evaluate(() => { document.querySelector('#carBackWait') && document.querySelector('#carBackWait').click(); });
  await new Promise(r => setTimeout(r, 800));
  await carPage.screenshot({ path: path.join(__dirname, '..', 'out', 'car_waiting.png') });

  console.log('--- console log ---');
  console.log(log.slice(0, 60).join('\n'));

  await browser.close();
  server.close();
})().catch(e => { console.error('TEST ERROR', e); process.exit(1); });