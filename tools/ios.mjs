// The iOS app end to end, on a Mac with the simulator: ios.mjs DEVICE PROFILE OUT. The app runs with AKEBONO_MADE_UP, and tools/relay.mjs on 8080.
// The simulator has no screen to capture, so a made-up picture stands in for ScreenCaptureKit. Everything after that is the real thing.
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { launch } from './browser.mjs';
const [device, profile, out] = process.argv.slice(2), app = 'com.lkjsxc.akebono';
const simctl = (...args) => execFileSync('xcrun', ['simctl', ...args], { encoding: 'utf8', env: { ...process.env,
  SIMCTL_CHILD_AKEBONO_MADE_UP: '1', SIMCTL_CHILD_AKEBONO_ALLOW: '1', SIMCTL_CHILD_AKEBONO_RELAYS: 'ws://localhost:8080', SIMCTL_CHILD_AKEBONO_PAGE: 'http://localhost:8080/?measure' } });
const sleep = ms => new Promise(r => setTimeout(r, ms));
let failed = 0;
const check = (name, ok, detail) => { console.log(`${ok ? 'pass' : 'FAIL'}  ${name}  ${JSON.stringify(detail) ?? ''}`); if (!ok) failed++; };

// Small, because GitHub's three cores make, encode, decode and show it all.
simctl('launch', '--terminate-running-process', device, app, '-side', '1280');
console.log('launched');
const folder = simctl('get_app_container', device, app, 'data').trim();
let link;
for (let i = 0; i < 120 && !link; i++) { await sleep(500); try { link = readFileSync(`${folder}/Documents/link`, 'utf8'); } catch {} }
check('the app gives a link', !!link);

const context = await launch(profile, { viewport: { width: 1100, height: 860 } }), page = context.pages()[0] ?? await context.newPage();
page.on('pageerror', e => check('no error in the page', false, String(e)));
const live = () => page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 60000 });
// Pictures and what the browser says of them, over some seconds.
const watch = ms => page.evaluate(async ms => {
  const read = async () => { const o = {}; (await window.link().pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp') o[s.kind] = s; if (s.type === 'codec') (o.codecs ??= {})[s.id] = s.mimeType; }); return o; };
  const a = await read(); await new Promise(r => setTimeout(r, ms)); const b = await read(), v = document.querySelector('#screen');
  return { perSecond: Math.round((b.video.framesDecoded - a.video.framesDecoded) / ms * 1000), size: [v.videoWidth, v.videoHeight], codec: b.codecs[b.video.codecId], back: window.link().shown(),
    sound: +(((b.audio?.totalAudioEnergy ?? 0) - (a.audio?.totalAudioEnergy ?? 0)).toFixed(4)), soundPackets: (b.audio?.packetsReceived ?? 0) - (a.audio?.packetsReceived ?? 0) };
}, ms);
try {
  await page.goto(link);
  await page.getByText(/^(Connect|接続する)$/).click({ timeout: 5000 });
  await live();
  check('pairs and shows a picture', true);
  await sleep(4000);
  const seen = await watch(4000);
  check('most pictures arrive', seen.perSecond >= 30, seen);
  check('none goes back in time', !seen.back, seen.back);
  check('sound arrives', seen.soundPackets > 100, seen.sound);
  const [w, h] = seen.size;
  await page.waitForFunction(w => { const v = document.querySelector('#screen'); return v.videoWidth > v.videoHeight !== w; }, w > h, { timeout: 30000 });
  check('follows a turned screen', true, await page.evaluate(() => [document.querySelector('#screen').videoWidth, document.querySelector('#screen').videoHeight]));
  check('offers no keys', await page.evaluate(() => ['back', 'home', 'recents', 'keyboard'].every(k => !document.querySelector(`[data-do=${k}]`).offsetParent)));
  await page.screenshot({ path: `${out}-page.png` });
  simctl('io', device, 'screenshot', `${out}-connected.png`);
  // Without the link: from the pairing alone.
  await page.goto('about:blank'); await page.goto(link.replace(/\.[^.]*$/, ''));
  await live();
  check('comes back without the link', true);
  await page.goto('about:blank'); await sleep(1500);
  simctl('io', device, 'screenshot', `${out}-after.png`);
} catch (error) {
  check('runs to the end', false, [String(error).split('\n')[0], await page.textContent('#title').catch(() => '')]);
  await page.screenshot({ path: `${out}-failed.png` }).catch(() => {});
  simctl('io', device, 'screenshot', `${out}-failed-app.png`);
  // Not its network chatter: that alone fills the log.
  writeFileSync(`${out}-failed.txt`, execFileSync('xcrun', ['simctl', 'spawn', device, 'log', 'show', '--last', '2m', '--style', 'compact', '--predicate',
    'process == "akebono" AND NOT subsystem BEGINSWITH "com.apple.UIKit" AND (messageType >= 16 OR eventMessage CONTAINS "-10" OR eventMessage CONTAINS "Transport")'], { encoding: 'utf8', maxBuffer: 1 << 28 }));
}
await Promise.race([context.close(), sleep(3000)]);
process.exit(failed ? 1 : 0);
