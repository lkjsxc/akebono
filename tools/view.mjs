// Drives the viewer in Chromium. view.mjs URL PROFILE OUT [measure COUNT]
// Prints one JSON line. PLAYWRIGHT names the playwright module's folder, CHROMIUM the browser.
import { createRequire } from 'node:module';
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
const [url, profile, out, mode, count = '60'] = process.argv.slice(2);
const context = await chromium.launchPersistentContext(profile, { executablePath: process.env.CHROMIUM, viewport: { width: 1100, height: 860 }, args: ['--autoplay-policy=no-user-gesture-required'] });
const page = context.pages()[0] ?? await context.newPage();
const problems = [];
page.on('pageerror', e => problems.push(String(e)));
page.on('console', m => { if (m.type() === 'error') problems.push(m.text()); });
const began = Date.now(), result = {};
try {
  await page.goto(url);
  await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 20000 });
  result.firstPictureMs = Date.now() - began;
  await page.waitForTimeout(1500);
  if (mode === 'measure') result.measure = await page.evaluate(n => window.measure(n, 250), +count);
  result.delayText = await page.textContent('#delay');
  result.notice = await page.evaluate(() => document.querySelector('#notice').hidden ? '' : document.querySelector('#notice').textContent);
} catch (error) {
  result.error = String(error).split('\n')[0];
  result.title = await page.textContent('#title').catch(() => '');
}
await page.screenshot({ path: `${out}.png` });
console.log(JSON.stringify({ ...result, problems }));
// Chromium can linger on a live connection; the result is already printed.
await Promise.race([context.close(), new Promise(r => setTimeout(r, 3000))]);
process.exit(0);
