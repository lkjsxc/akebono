// Drives the viewer in Chromium: view.mjs URL PROFILE OUT [measure COUNT | tour]
// Prints one JSON line. PLAYWRIGHT names the playwright module's folder, CHROMIUM the browser; RECORD a folder for a video of the page.
import { createRequire } from 'node:module';
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
const [url, profile, out, mode, count = '60'] = process.argv.slice(2);
const viewport = { width: 1100, height: 860 };
const context = await chromium.launchPersistentContext(profile, { executablePath: process.env.CHROMIUM, viewport, args: ['--autoplay-policy=no-user-gesture-required'],
  ...process.env.RECORD && { recordVideo: { dir: process.env.RECORD, size: viewport } } });
const page = context.pages()[0] ?? await context.newPage();
const problems = [];
page.on('pageerror', e => problems.push(String(e)));
page.on('console', m => { if (m.type() === 'error') problems.push(m.text()); });
const began = Date.now(), result = {};
const at = (x, y) => page.evaluate(([x, y]) => {
  const v = document.querySelector('#screen'), b = v.getBoundingClientRect(), s = Math.min(b.width / v.videoWidth, b.height / v.videoHeight);
  return [b.left + b.width / 2 + (x - .5) * v.videoWidth * s, b.top + b.height / 2 + (y - .5) * v.videoHeight * s];
}, [x, y]);
// Something to see: home, the app drawer by a swipe, a search typed into it, and back.
async function tour() {
  await page.click('[data-do=home]'); await page.waitForTimeout(1500);
  await page.mouse.move(...await at(.5, .75)); await page.mouse.down();
  const path = []; for (let i = 1; i <= 8; i++) path.push(await at(.5, .75 - .5 * i / 8));
  for (const point of path) { await page.mouse.move(...point); await page.waitForTimeout(8); }
  await page.mouse.up(); await page.waitForTimeout(1500);
  await page.mouse.click(...await at(.45, .13)); await page.waitForTimeout(1000); // The drawer's search field.
  await page.keyboard.type('settings', { delay: 90 }); await page.waitForTimeout(2000);
  await page.click('[data-do=back]'); await page.waitForTimeout(700);
  await page.click('[data-do=home]'); await page.waitForTimeout(1500);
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
console.log(JSON.stringify({ ...result, problems }));
// Chromium can linger on a live connection; the result is already printed.
await Promise.race([context.close(), new Promise(r => setTimeout(r, 5000))]);
process.exit(0);
