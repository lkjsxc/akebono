// The iOS app end to end, on a Mac: ios.mjs APP PROFILE OUT, with tools/relay.mjs on 8080. APP is a debug build for Mac Catalyst: the same code, without the
// simulator, which alone keeps GitHub's three cores busy. A Mac shows no iPhone's screen, so a made-up picture stands in for ScreenCaptureKit.
// Everything after that is the real thing. SIDE is the picture's longer side, 0 for a whole iPhone's.
import { spawn } from 'node:child_process';
import { openSync, readFileSync, rmSync } from 'node:fs';
import { resolve } from 'node:path';
import { launch } from './browser.mjs';
const [path, profile, out] = process.argv.slice(2), file = resolve(`${out}-link`), log = openSync(`${out}-app.txt`, 'w');
const sleep = ms => new Promise(r => setTimeout(r, ms));
let failed = 0;
const check = (name, ok, detail) => { console.log(`${ok ? 'pass' : 'FAIL'}  ${name}  ${JSON.stringify(detail) ?? ''}`); if (!ok) failed++; };

rmSync(file, { force: true });
const app = spawn(`${path}/Contents/MacOS/akebono`, ['-side', process.env.SIDE ?? '1280'], { stdio: ['ignore', log, log], env: { ...process.env,
  AKEBONO_MADE_UP: file, AKEBONO_ALLOW: '1', AKEBONO_RELAYS: 'ws://localhost:8080', AKEBONO_PAGE: 'http://localhost:8080/?measure&relays=ws://localhost:8080' } });
app.on('exit', (code, signal) => { if (!ending) check('the app keeps running', false, [code, signal]); });
let ending = false, link;
for (let i = 0; i < 60 && !link; i++) { await sleep(500); try { link = readFileSync(file, 'utf8'); } catch {} }
check('the app gives a link', !!link);
rmSync(file, { force: true });

const context = await launch(profile, { viewport: { width: 1100, height: 860 } }), page = context.pages()[0] ?? await context.newPage();
page.on('pageerror', e => check('no error in the page', false, String(e)));
const live = () => page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 60000 });
// Pictures and what the browser says of them, over some seconds.
const watch = ms => page.evaluate(async ms => {
  const read = async () => { const o = {}; (await window.link().pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp') o[s.kind] = s; if (s.type === 'codec') { (o.codecs ??= {})[s.id] = s.mimeType; if (/audio/.test(s.mimeType)) (o.formats ??= {})[s.id] = `${s.mimeType} ${s.sdpFmtpLine}`; } }); return o; };
  const a = await read(); await new Promise(r => setTimeout(r, ms)); const b = await read(), v = document.querySelector('#screen');
  return { perSecond: Math.round((b.video.framesDecoded - a.video.framesDecoded) / ms * 1000), size: [v.videoWidth, v.videoHeight], codec: b.codecs[b.video.codecId], back: window.link().shown(),
    sound: +(((b.audio?.totalAudioEnergy ?? 0) - (a.audio?.totalAudioEnergy ?? 0)).toFixed(4)), soundPackets: (b.audio?.packetsReceived ?? 0) - (a.audio?.packetsReceived ?? 0),
    // Of a hundred samples, how many the browser had to make up; and how fast they are played, which shows a wrong rate.
    soundMissing: Math.round(100 * (b.audio.concealedSamples - a.audio.concealedSamples) / (b.audio.totalSamplesReceived - a.audio.totalSamplesReceived)),
    soundRate: Math.round((b.audio.totalSamplesReceived - a.audio.totalSamplesReceived) / ms * 1000),
    soundStretched: (b.audio.insertedSamplesForDeceleration + b.audio.removedSamplesForAcceleration) - (a.audio.insertedSamplesForDeceleration + a.audio.removedSamplesForAcceleration),
    soundFormat: Object.values(b.formats) };
}, ms);
try {
  await page.goto(link);
  await page.getByText(/^(Connect|接続)$/).click({ timeout: 5000 });
  await live();
  check('pairs and shows a picture', true);
  await page.evaluate(() => window.link().addEventListener('flow', e => { window.lastFlow = e.detail; }));
  await sleep(4000);
  const seen = await watch(4000);
  const flow = await page.evaluate(() => window.lastFlow);
  check('host measurements reach the viewer', flow?.index > 1 && flow.screen > 0 && flow.sent > 0 && flow.most === 60 &&
    Number.isFinite(flow.encodeMs) && Number.isFinite(flow.waitMs) && flow.past.length <= 20 && flow.past.at(-1) === flow.screen, flow);
  check('most pictures arrive', seen.perSecond >= 30, seen);
  check('none goes back in time', !seen.back, seen.back);
  check('sound arrives whole', seen.sound > .05 && seen.soundMissing < 5, seen.soundMissing);
  const [w, h] = seen.size;
  await page.waitForFunction(w => { const v = document.querySelector('#screen'); return v.videoWidth > v.videoHeight !== w; }, w > h, { timeout: 30000 });
  check('follows a turned screen', true, await page.evaluate(() => [document.querySelector('#screen').videoWidth, document.querySelector('#screen').videoHeight]));
  check('offers no keys', await page.evaluate(() => ['back', 'home', 'recents', 'keyboard'].every(k => !document.querySelector(`[data-do=${k}]`).offsetParent)));
  await page.screenshot({ path: `${out}-page.png` });
  // Without the link: from the pairing alone.
  await page.goto('about:blank'); await page.goto(link.replace(/\.[^.]*$/, ''));
  await live();
  check('comes back without the link', true);
  await page.goto('about:blank'); await sleep(1500);
} catch (error) {
  check('runs to the end', false, [String(error).split('\n')[0], await page.textContent('#title').catch(() => '')]);
  await page.screenshot({ path: `${out}-failed.png` }).catch(() => {});
}
await Promise.race([context.close(), sleep(3000)]);
ending = true;
app.kill();
process.exit(failed ? 1 : 0);
