// Drives the viewer in Chromium: view.mjs URL PROFILE OUT [measure COUNT | tour]
// Prints one JSON line. PLAYWRIGHT names the playwright module's folder, CHROMIUM the browser; RECORD a folder for
// the page as JPEG frames, 1920 by 1080, with frames.txt for ffmpeg's concat reader.
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
const [url, profile, out, mode, count = '60'] = process.argv.slice(2);
const record = process.env.RECORD, viewport = record ? { width: 1920, height: 1080 } : { width: 1100, height: 860 };
const context = await chromium.launchPersistentContext(profile, { executablePath: process.env.CHROMIUM, viewport, args: ['--autoplay-policy=no-user-gesture-required'] });
const page = context.pages()[0] ?? await context.newPage();
const problems = [];
page.on('pageerror', e => problems.push(String(e)));
page.on('console', m => { if (m.type() === 'error') problems.push(m.text()); });
const began = Date.now(), result = {};
const at = (x, y) => page.evaluate(([x, y]) => {
  const v = document.querySelector('#screen'), b = v.getBoundingClientRect(), s = Math.min(b.width / v.videoWidth, b.height / v.videoHeight);
  return [b.left + b.width / 2 + (x - .5) * v.videoWidth * s, b.top + b.height / 2 + (y - .5) * v.videoHeight * s];
}, [x, y]);
const frames = [];
async function startRecording() {
  mkdirSync(record, { recursive: true });
  // A browser without a window draws no pointer.
  await page.addInitScript(() => addEventListener('DOMContentLoaded', () => {
    const dot = Object.assign(document.createElement('div'), { style: 'position:fixed;z-index:9;left:-40px;top:-40px;width:22px;height:22px;margin:-11px;border-radius:50%;border:2px solid #fff;background:#d8432b99;pointer-events:none;transition:scale .12s' });
    document.documentElement.append(dot);
    addEventListener('pointermove', e => { dot.style.left = `${e.clientX}px`; dot.style.top = `${e.clientY}px`; }, true);
    addEventListener('pointerdown', () => dot.style.scale = .65, true);
    addEventListener('pointerup', () => dot.style.scale = 1, true);
  }));
  const cdp = await context.newCDPSession(page);
  cdp.on('Page.screencastFrame', ({ data, metadata, sessionId }) => {
    cdp.send('Page.screencastFrameAck', { sessionId }).catch(() => {});
    const name = `${String(frames.length).padStart(5, '0')}.jpg`;
    writeFileSync(`${record}/${name}`, Buffer.from(data, 'base64'));
    frames.push([name, metadata.timestamp]);
  });
  await cdp.send('Page.startScreencast', { format: 'jpeg', quality: 88, maxWidth: 1920, maxHeight: 1080 });
}
// Something to see: home, the app drawer by a swipe, Settings, scrolling, a search typed there, and home.
async function tour() {
  await page.click('[data-do=home]'); await page.waitForTimeout(1500);
  await page.mouse.move(...await at(.5, .75)); await page.mouse.down();
  const path = []; for (let i = 1; i <= 8; i++) path.push(await at(.5, .75 - .5 * i / 8));
  for (const point of path) { await page.mouse.move(...point); await page.waitForTimeout(8); }
  await page.mouse.up(); await page.waitForTimeout(1500);
  const press = async (x, y, rest) => { await page.mouse.move(...await at(x, y), { steps: 12 }); await page.waitForTimeout(250); await page.mouse.down(); await page.mouse.up(); await page.waitForTimeout(rest); };
  await press(.85, .72, 2200); // Settings, whose search asks nothing of the web.
  await page.mouse.move(...await at(.5, .6), { steps: 12 });
  for (const way of [1, 1, -1, -1]) { for (let i = 0; i < 14; i++) { await page.mouse.wheel(0, 22 * way); await page.waitForTimeout(16); } await page.waitForTimeout(1000); }
  await press(.45, .105, 1500);
  await page.keyboard.type('dark theme', { delay: 90 }); await page.waitForTimeout(4000);
  await page.click('[data-do=home]'); await page.waitForTimeout(1800);
}
try {
  // A local test relay can run tools/shape.py on another port. Change only
  // the viewer leg, leaving the phone and signaling server untouched.
  if (process.env.TURN_PROXY_PORT) {
    await page.addInitScript(port => {
      const Native = window.RTCPeerConnection;
      window.RTCPeerConnection = class extends Native {
        setConfiguration(config) {
          for (const server of config.iceServers) {
            server.urls = server.urls.map(url => url.replace(/^(turn:[^:]+:)\d+(?=\?transport=udp$)/, (_, prefix) => prefix + port));
          }
          super.setConfiguration(config);
        }
      };
    }, Number(process.env.TURN_PROXY_PORT));
  }
  if (record) await startRecording();
  await page.goto(url);
  // A browser that has not opened this device before asks first.
  await page.waitForFunction(() => document.querySelector('#title').textContent || !document.querySelector('#stage').hidden);
  await page.getByText(/^(Connect|接続する)$/).click({ timeout: 1000 }).catch(() => {});
  // Long enough for someone to press Allow on the device.
  await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 40000 });
  result.firstPictureMs = Date.now() - began;
  await page.waitForTimeout(1500);
  if (mode === 'measure') result.measure = await page.evaluate(n => window.measure(n, 250), +count);
  if (mode === 'tour') await tour();
  result.delayText = await page.textContent('#delay');
  result.notice = await page.evaluate(() => document.querySelector('#notice').hidden ? '' : document.querySelector('#notice').textContent);
} catch (error) {
  result.error = String(error).split('\n')[0];
  result.title = await page.textContent('#title').catch(() => '');
}
await page.screenshot({ path: `${out}.png` }).catch(() => {});
frames.sort((a, b) => a[1] - b[1]); // They can arrive out of order.
if (record) writeFileSync(`${record}/frames.txt`, frames.map(([name, at], i) => `file ${name}\nduration ${((frames[i + 1]?.[1] ?? at + 1) - at).toFixed(4)}\n`).join(''));
console.log(JSON.stringify({ ...result, problems }));
// Chromium can linger on a live connection; the result is already printed.
await Promise.race([context.close(), new Promise(r => setTimeout(r, 5000))]);
process.exit(0);
