// Shared by try.mjs and life.mjs: adb, one viewer, and named checks.
import { execFileSync } from 'node:child_process';
import { launch } from './browser.mjs';
const [address, profile, outName, only = ''] = process.argv.slice(2);
// The page as these tools use it, with its measuring parts.
export const measuring = link => link.replace(/\/(\?|#)/, (_, c) => c === '?' ? '/?measure&' : '/?measure#');
export const out = outName, url = measuring(address);
export const run = (file, args, timeout = 10000) => execFileSync(file, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout });
export const adb = (...args) => run('adb', args);
export const sleep = ms => new Promise(r => setTimeout(r, ms));
const results = [];
export const check = async (name, test) => {
  if (name !== 'picture' && !new RegExp(only).test(name)) return;
  let ok = false, detail;
  try { [ok, detail] = await test(); } catch (e) { detail = String(e).split('\n')[0]; }
  results.push(ok);
  console.log(`${ok ? 'pass' : 'FAIL'}  ${name}  ${detail === undefined ? '' : JSON.stringify(detail)}`);
  if (!ok && name === 'picture') await finish(); // Nothing after it can pass, and each check would wait out its limit.
};
export const context = await launch(profile, { viewport: { width: 1100, height: 860 }, locale: process.env.VIEWER_LOCALE });
export const page = context.pages()[0] ?? await context.newPage();
export const live = (timeout = 40000) => page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden && document.querySelector('#notice').hidden, null, { timeout });
// Opens an address; a browser that has not opened the device before asks first.
export const visit = async to => {
  await page.goto('about:blank'); await page.goto(to);
  await page.waitForFunction(() => document.querySelector('#title').textContent || !document.querySelector('#stage').hidden);
  await page.getByText(/^(Connect|接続する)$/).click({ timeout: 500 }).catch(() => {});
};
export const finish = async () => {
  await page.screenshot({ path: `${out}.png` });
  await Promise.race([context.close(), sleep(3000)]);
  console.log(`${results.filter(Boolean).length} of ${results.length} passed`);
  process.exit(results.every(Boolean) ? 0 : 1);
};
