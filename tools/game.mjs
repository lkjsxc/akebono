// Delay, pacing and picture quality while something like a game moves: game.mjs URL PROFILE OUT [SECONDS] [TAPS] [FRAMES]
// Needs a debug build that is on, sharing and allowed to control. Emulator and browser run on this machine; the two clocks are compared first.
// Prints one JSON line. OUT-N.png are frames as the viewer decoded them, OUT-N-source.png the same moments drawn again on the device, for quality.
import { execFile, execFileSync, spawn } from 'node:child_process';
import { writeFileSync } from 'node:fs';
import { launch, shaped } from './browser.mjs';
const [address, profile, out, seconds = '20', taps = '20', count = '3'] = process.argv.slice(2);
const adb = (...args) => execFileSync('adb', args, { maxBuffer: 1 << 26, stdio: ['ignore', 'pipe', 'ignore'], timeout: 20000 });
const sleep = ms => new Promise(r => setTimeout(r, ms));
const url = address.replace(/\/(\?|#)/, (_, c) => c === '?' ? '/?measure&' : '/?measure#');

/** How far the device's clock is ahead, in ms, from the quickest of 40 questions. */
async function ahead() {
  const shell = spawn('adb', ['shell'], { stdio: ['pipe', 'pipe', 'ignore'] });
  let best = { rtt: 1e9 }, heard;
  shell.stdout.on('data', data => heard?.(String(data)));
  const now = () => performance.timeOrigin + performance.now();
  for (let i = 0; i < 40; i++) {
    const sent = now(), text = await new Promise(resolve => { heard = resolve; shell.stdin.write('echo $EPOCHREALTIME\n'); }), back = now();
    if (back - sent < best.rtt) best = { rtt: back - sent, ahead: parseFloat(text) * 1000 - (sent + back) / 2 };
    await sleep(15);
  }
  shell.kill();
  return best;
}
const scene = (...extra) => adb('shell', 'am', 'start', '-n', 'com.lkjsxc.akebono/.GameActivity', ...extra);

adb('logcat', '-c'); scene(); await sleep(2500);
const clock = await ahead();
const context = await launch(profile, { viewport: { width: 1920, height: 1080 } });
const page = context.pages()[0] ?? await context.newPage();
const result = { clockRttMs: +clock.rtt.toFixed(1) };
try {
  await shaped(page);
  if (process.env.NARROW) await (await import('./narrow.mjs')).narrow(page);
  const opened = performance.now();
  await page.goto(url);
  await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 40000 });
  result.firstPictureMs = Math.round(performance.now() - opened);
  Object.assign(result, await page.evaluate(async ([seconds, taps, ahead, settle]) => {
    const video = document.querySelector('#screen'), rest = ms => new Promise(r => setTimeout(r, ms));
    const canvas = new OffscreenCanvas(32, 2), context = canvas.getContext('2d', { willReadFrequently: true });
    const read = () => {
      const unit = video.videoWidth / 1280;
      context.imageSmoothingEnabled = false;
      context.drawImage(video, 0, 16 * unit, 512 * unit, 8 * unit, 0, 0, 32, 1);
      context.drawImage(video, 0, 68 * unit, 512 * unit, 8 * unit, 0, 1, 32, 1);
      const d = context.getImageData(0, 0, 32, 2).data;
      let stamp = 0;
      for (let i = 0; i < 32; i++) stamp = stamp * 2 + (d[i * 4 + 1] > 128 ? 1 : 0);
      return { stamp, white: d[(32 + 8) * 4 + 1] > 128 };
    };
    const inbound = async () => { let v; const all = await window.link().pc.getStats(); all.forEach(s => { if (s.type === 'inbound-rtp' && s.kind === 'video') v = { ...s, codec: all.get(s.codecId)?.mimeType }; }); return v; };
    const spread = list => { const v = [...list].sort((a, b) => a - b), at = q => v.length ? +v[Math.min(v.length - 1, Math.floor(q * v.length))].toFixed(1) : null; return { n: v.length, median: at(.5), p95: at(.95), worst: at(1) }; };
    const frames = []; let wanted, going = true;
    const look = (_, frame) => {
      const seen = read(), due = performance.timeOrigin + frame.expectedDisplayTime;
      const wall = Math.round(due + ahead), base = wall - wall % 2 ** 32;
      frames.push({ due: frame.expectedDisplayTime, came: frame.receiveTime, count: frame.presentedFrames, late: due + ahead - (base + seen.stamp), stamp: seen.stamp, white: seen.white });
      wanted?.(frames.at(-1));
      if (going) video.requestVideoFrameCallback(look);
    };
    video.requestVideoFrameCallback(look);
    const joined = performance.now();
    const heard = async () => { let v; (await window.link().pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp' && s.kind === 'audio') v = s; }); return v ?? {}; };
    const ramp = [];
    for (const s of [1, 2, 5]) { await rest(joined + s * 1000 - performance.now()); const v = await inbound(); ramp.push([s, v.frameWidth, v.bytesReceived]); }
    await rest(settle * 1000);
    const soundBefore = await heard(), before = await inbound(), from = frames.length;
    await rest(seconds * 1000);
    const after = await inbound(), soundAfter = await heard(), shown = frames.slice(from);
    const time = (after.timestamp - before.timestamp) / 1000, per = (a, b) => +(1000 * (after[a] - before[a]) / (after[b] - before[b])).toFixed(1);
    const fresh = shown.filter((f, i) => !i || f.stamp !== shown[i - 1].stamp);
    const touches = [];
    for (let i = 0; i < taps; i++) {
      const was = frames.at(-1).white;
      const start = performance.now();
      const seen = new Promise(resolve => { const limit = setTimeout(() => resolve(null), 2000); wanted = f => { if (f.white !== was) { clearTimeout(limit); resolve(f.due - start); } }; });
      window.link().send({ k: 'd', i: 5000 + i, x: .5, y: .6 });
      setTimeout(() => window.link().send({ k: 'u', i: 5000 + i, x: .5, y: .6 }), 40);
      const delay = await seen; wanted = null;
      if (delay !== null) touches.push(delay);
      await rest(300 + Math.random() * 60);
    }
    going = false;
    return {
      firstSecondsMs: [0, 1, 2, 3, 4, 5].map(n => spread(frames.filter(f => f.due >= joined + n * 1000 && f.due < joined + n * 1000 + 1000).map(f => f.late)).median),
      glassMs: spread(shown.map(f => f.late).filter(l => l > -50 && l < 5000)), touchMs: spread(touches),
      shownPerSecond: +(fresh.length / time).toFixed(1), gapMs: spread(fresh.slice(1).map((f, i) => f.due - fresh[i].due)),
      arrivalGapMs: spread(fresh.slice(1).map((f, i) => (f.came - fresh[i].came) / Math.max(1, f.count - fresh[i].count))), callbacksMissed: shown.at(-1).count - shown[0].count - shown.length + 1,
      // Pictures that show an earlier moment than the one before them, and by how much. A picture seldom misreads one of its cells: such a step is far larger.
      backMs: shown.slice(1).map((f, i) => shown[i].stamp - f.stamp).filter(ms => ms > 0 && ms < 1000),
      // How far the time between two pictures as shown is from the time between them on the device.
      unevenMs: spread(fresh.slice(1).map((f, i) => Math.abs((f.stamp - fresh[i].stamp) - (f.due - fresh[i].due)))),
      // What the page itself says of the delay, to hold against glassMs.
      saidMs: window.link().late(),
      dropped: after.framesDropped - before.framesDropped,
      gapsOver50: fresh.slice(1).filter((f, i) => f.due - fresh[i].due > 50).length,
      size: `${after.frameWidth}x${after.frameHeight}`, mbps: +((after.bytesReceived - before.bytesReceived) * 8 / time / 1e6).toFixed(1),
      codec: after.codec, qp: +((after.qpSum - before.qpSum) / (after.framesDecoded - before.framesDecoded)).toFixed(1), decodedPerSecond: +((after.framesDecoded - before.framesDecoded) / time).toFixed(1),
      jitterMs: per('jitterBufferDelay', 'jitterBufferEmittedCount'), decodeMs: per('totalDecodeTime', 'framesDecoded'), processingMs: per('totalProcessingDelay', 'framesDecoded'),
      soundJitterMs: +(1000 * (soundAfter.jitterBufferDelay - soundBefore.jitterBufferDelay) / (soundAfter.jitterBufferEmittedCount - soundBefore.jitterBufferEmittedCount)).toFixed(1),
      lost: after.packetsLost - before.packetsLost, freezes: after.freezeCount - before.freezeCount, ramp, relayed: (await window.link().path())?.relayed,
    };
  }, [+seconds, +taps, clock.ahead, +(process.env.SETTLE ?? 3)]));
  // The frames as decoded, with the time that each shows.
  const shots = await page.evaluate(async count => {
    const video = document.querySelector('#screen'), all = [];
    for (let n = 0; n < count; n++) {
      await new Promise(r => setTimeout(r, 400));
      all.push(await new Promise(resolve => video.requestVideoFrameCallback(async () => {
        const w = video.videoWidth, h = video.videoHeight, unit = w / 1280, canvas = new OffscreenCanvas(w, h), c = canvas.getContext('2d');
        c.drawImage(video, 0, 0);
        let stamp = 0;
        for (let i = 0; i < 32; i++) stamp = stamp * 2 + (c.getImageData(Math.round((i * 16 + 8) * unit), Math.round(20 * unit), 1, 1).data[1] > 128 ? 1 : 0);
        const blob = await canvas.convertToBlob({ type: 'image/png' }), bytes = new Uint8Array(await blob.arrayBuffer());
        let text = ''; for (let i = 0; i < bytes.length; i += 8192) text += String.fromCharCode(...bytes.subarray(i, i + 8192));
        resolve([stamp, btoa(text)]);
      })));
    }
    return all;
  }, +count);
  // With files/late, how many pictures of the screen were given back before they were read.
  result.unread = adb('logcat', '-d', '-s', 'akebono').toString().match(/Given back unread: .*/g)?.at(-1);
  await page.screenshot({ path: `${out}.png` });
  await Promise.race([context.close(), sleep(4000)]);
  const wall = Date.now(), base = wall - wall % 2 ** 32;
  for (const [i, [stamp, png]] of shots.entries()) {
    writeFileSync(`${out}-${i}.png`, Buffer.from(png, 'base64'));
    scene('--el', 'at', String(base + stamp)); await sleep(500);
    writeFileSync(`${out}-${i}-source.png`, adb('exec-out', 'screencap', '-p'));
  }
  // Compared at the device's own size, as a big screen would enlarge it; the cells and the bar are left out.
  const score = (kind, i) => new Promise(resolve => execFile('ffmpeg', ['-hide_banner', '-i', `${out}-${i}.png`, '-i', `${out}-${i}-source.png`, '-lavfi',
    `[0][1]scale2ref=flags=bicubic[a][b];[a]crop=iw:ih*0.8:0:ih*0.2,format=yuv444p[c];[b]crop=iw:ih*0.8:0:ih*0.2,format=yuv444p[d];[c][d]${kind}`, '-f', 'null', '-'],
  (_, __, text) => resolve(+(kind === 'ssim' ? /Y:([\d.]+)/ : /y:([\d.]+)/).exec(text)?.[1])));
  for (const kind of ['ssim', 'psnr']) result[kind] = await Promise.all(shots.map((_, i) => score(kind, i)));
} catch (error) { result.error = String(error).split('\n').slice(0, 3).join(' '); }
console.log(JSON.stringify(result));
process.exit(result.error ? 1 : 0);
