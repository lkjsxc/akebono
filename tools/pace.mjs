// How evenly the viewer shows a moving picture: pace.mjs URL PROFILE [SECONDS]. Same needs as try.mjs, with GameActivity in front.
// Prints for each second pictures/mean gap/spread of the gaps as they are ready, then what is shown: how many come more than 12 ms off the
// time that lay between them on the device. It reads no pixels, which would itself delay pictures.
import { launch } from './browser.mjs';
const [url, profile, seconds = 8] = process.argv.slice(2);
const context = await launch(profile, { viewport: { width: 1280, height: 720 } }), page = context.pages()[0] ?? await context.newPage();
if (process.env.NARROW) await (await import('./narrow.mjs')).narrow(page);
await page.goto(url.replace(/\/(\?|#)/, (_, c) => c === '?' ? '/?measure&' : '/?measure#'));
await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0, null, { timeout: 30000 });
console.log(await page.evaluate(async seconds => {
  const get = async () => { let v; (await link().pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp' && s.kind === 'video') v = s; }); return v; };
  await new Promise(r => setTimeout(r, 5000));
  const lines = [], video = document.querySelector('#screen'), seen = []; const look = (_, f) => { seen.push([f.expectedDisplayTime, f.rtpTimestamp / 90, f.presentedFrames, f.expectedDisplayTime - f.receiveTime, Math.max(f.width, f.height)]); video.requestVideoFrameCallback(look); }; video.requestVideoFrameCallback(look); let a = await get(); const first = a.bytesReceived;
  for (let i = 0; i < seconds; i++) { await new Promise(r => setTimeout(r, 1000)); const b = await get(), n = b.framesDecoded - a.framesDecoded, m = (b.totalInterFrameDelay - a.totalInterFrameDelay) / n;
    lines.push([n, Math.round(m * 1e3), Math.round(1e3 * Math.sqrt(Math.max(0, (b.totalSquaredInterFrameDelay - a.totalSquaredInterFrameDelay) / n - m * m)))].join('/')); a = b; }
  const off = [], held = seen.map(s => s[3]).sort((x, y) => x - y); let missed = 0;
  for (let i = 1; i < seen.length; i++) { missed += seen[i][2] - seen[i - 1][2] - 1; off.push(Math.abs(seen[i][0] - seen[i - 1][0] - (seen[i][1] - seen[i - 1][1]))); }
  // Each change of size starts the encoder anew. With the longest wait around it.
  const sizes = []; for (let i = 0; i < seen.length; i++) if (!i || seen[i][4] !== seen[i - 1][4]) { const near = seen.slice(Math.max(0, i - 3), i + 4).map(s => s[0]); sizes.push(`${seen[i][4]}${i ? `(${Math.round(Math.max(...near.slice(1).map((t, k) => t - near[k])))} ms)` : ''}`); }
  // How often each time between two pictures occurs, as taken on the device and as shown, rounded to 4 ms: "32:200 36:90".
  const steps = at => { const n = {}; for (let i = 1; i < seen.length; i++) if (seen[i][2] - seen[i - 1][2] === 1) { const ms = 4 * Math.round((seen[i][at] - seen[i - 1][at]) / 4); n[ms] = (n[ms] ?? 0) + 1; } return Object.entries(n).map(e => e.join(':')).join(' '); };
  off.sort((x, y) => x - y); const late = off.filter(x => x > 12).length;
  return lines.join(' ') + ` | shown ${(seen.length / seconds).toFixed(1)}/s, off the beat by over 12 ms: ${Math.round(100 * late / off.length)}%, p95 ${off[Math.floor(off.length * .95)].toFixed(0)} ms, unseen ${missed}, received to shown ${held[held.length >> 1].toFixed(0)} ms | ` + ((a.bytesReceived - first) * 8e-6 / seconds).toFixed(1) + 'Mb ' + a.frameWidth + 'x' + a.frameHeight + `\n  taken ${steps(1)}\n  shown ${steps(0)}\n  long side ${sizes.join(' ')}`;
}, +seconds));
await Promise.race([context.close(), new Promise(r => setTimeout(r, 3000))]); process.exit();
