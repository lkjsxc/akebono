// The viewer's "What is slow?" with each part made slow in turn: speed.mjs URL PROFILE OUT [CASES]. Same needs as try.mjs, with GameActivity in front.
// CASES of even, here, cut. Prints what it says each second and keeps a picture of each. For a slow device write a number into files/late first (Late.kt),
// for a slow network set NARROW and LAN (narrow.mjs).
import { adb, context, out, page, sleep, url, visit } from './lib.mjs';
const cases = (process.argv[5] ?? 'even,here,cut').split(',');
if (process.env.NARROW) await (await import('./narrow.mjs')).narrow(page);
await visit(url);
await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0, null, { timeout: 40000 });
if (await page.locator('#speed').isHidden()) await page.locator('[data-do=speed]').click();
const read = () => page.evaluate(() => [document.querySelector('#verdict').textContent, ...[...document.querySelectorAll('#flow tr')].map(tr => [...tr.cells].slice(2).map(td => td.textContent).join(' ')), document.querySelector('#gap').hidden ? '' : document.querySelector('#gap').textContent].join(' | '));
const watch = async (name, seconds, shot = seconds - 1) => { for (let i = 0; i < seconds; i++) { await sleep(1000); console.log(name, i + 1, await read()); if (i === shot) await page.screenshot({ path: `${out}-${name}.png` }); } };
const net = way => adb('shell', 'cmd', 'connectivity', 'airplane-mode', way);
for (const one of cases) {
  if (one === 'here') {
    const cdp = await context.newCDPSession(page);
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: 20 });
    await page.evaluate(() => { window.busy = setInterval(() => { const end = performance.now() + 60; while (performance.now() < end); }, 70); });
    await watch(one, 9);
    await page.evaluate(() => clearInterval(window.busy)); await cdp.send('Emulation.setCPUThrottlingRate', { rate: 1 });
  } else if (one === 'cut') {
    try { net('enable'); await watch('cut', 5); } finally { net('disable'); }
    await watch('after', 14);
  } else await watch(one, 9);
}
await Promise.race([context.close(), sleep(3000)]); process.exit();
