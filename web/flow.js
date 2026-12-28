import { pace } from './timing.js';
// Which part is slow: the device, the network, or this side. It compares, second by second, how many pictures each step passed on. No interface here.
const sum = (rows, key) => rows.reduce((all, row) => all + (row[key] ?? 0), 0);
const mean = rows => { const all = rows.filter(Number.isFinite); return all.length ? all.reduce((a, b) => a + b) / all.length : undefined; };
// The two ends' seconds do not begin together, so a few pictures may always be on the way.
const behind = (after, before, share = .15) => before - after > Math.max(6, before * share);

export function flow() {
  const device = [], here = [];
  let before, ticked, checked, arrived, slept = false, gap, told, said, once, settled = 0;

  /** What the device says of its last second, see Speed.kt. Times are in ms, by this page's clock. */
  const hear = (m, now) => {
    const number = key => Number.isFinite(m[key]) ? m[key] : undefined;
    device.push({ at: now, screen: number('screen'), sent: number('sent'), encodeMs: number('encodeMs'), waitMs: number('waitMs'), most: number('most'), limit: m.limit });
    if (device.length > 3) device.shift();
    if (Array.isArray(m.past)) told = { at: now, past: m.past.filter(Number.isFinite) };
  };

  /** Every second, connected or not. Where it is late this page slept or hung: nobody looked meanwhile, so nothing is known of the network then. */
  const awake = now => { if (now - ticked > 1900) slept = true; ticked = now; };

  /** One second here: the browser's totals (timing.js), the round trip, and how many pictures the page saw shown. Another connection starts new totals. */
  const second = (v, trip, shown, now) => {
    const last = before?.of === v.of ? before : undefined;
    const came = v.arrived - (last?.arrived ?? 0);
    awake(now);
    if (last && now - checked > 1900) slept = true;
    // Between two connections nobody counts. That belongs to a break which had begun before; a device that only begins anew makes none.
    if (arrived !== undefined && (slept || before && !last && checked - arrived <= 1900)) arrived = now;
    checked = now;
    // Sound comes all the time, also from a still and silent device. So where nothing comes, the way is cut, or the device has stopped.
    if (came > 0) {
      if (arrived !== undefined && now - arrived > 1900) gap = { at: Date.now() - (now - arrived), end: now, seconds: Math.round((now - arrived) / 1000) - 1 || 1 };
      arrived = now;
    }
    if (gap && !gap.known && told?.at > gap.end) {
      // What the device did meanwhile. Its account of the break may itself come late, so the newest one counts.
      const since = Math.round((told.at - gap.end) / 1000), during = told.past.slice(0, told.past.length - since).slice(-gap.seconds);
      gap.busy = during.length > 0 && during.filter(n => n >= 5).length >= during.length / 2;
      gap.known = since >= 2;
    }
    before = v;
    if (!last || slept) { settled = 0; here.length = 0; slept = false; return; }
    if (!(v.at > last.at)) return;
    settled++;
    const rate = 1000 / (v.at - last.at), each = (time, count) => { const n = v[count] - last[count]; return n > 0 ? 1000 * (v[time] - last[time]) / n : undefined; };
    const [, beat, spread] = pace(last, v);
    here.push({ bunched: spread > beat, came: (v.framesReceived - last.framesReceived) * rate, decoded: (v.framesDecoded - last.framesDecoded) * rate, shown: shown === undefined ? undefined : shown * rate,
      decodeMs: each('totalDecodeTime', 'framesDecoded'), bufferMs: each('jitterBufferDelay', 'jitterBufferEmittedCount') - (v.hold ?? 0), trip });
    if (here.length > 3) here.shift();
  };

  const judge = now => {
    if (arrived !== undefined && now - arrived > 1900) return 'silent';
    if (settled < 5) return; // The first pictures come late and in a crowd.
    const came = sum(here, 'came'), decoded = sum(here, 'decoded'), ms = key => mean(here.map(row => row[key]));
    // A screen may be slower than the pictures come. All show 60 a second. Of pictures that come in a bunch only the last can be seen, on any screen.
    const unseen = here.every(row => row.shown !== undefined) && behind(sum(here, 'shown'), here.reduce((all, row) => all + Math.min(row.decoded, 60), 0), .25); // The browser may forget to tell of some.
    const fresh = device.length === 3 && now - device[2].at < 2500;
    if (fresh) {
      const sent = sum(device, 'sent'), limit = device[2].limit, wanted = Math.min(sum(device, 'screen'), 3 * (device[2].most || 60));
      if (behind(came, sent)) return 'network';
      // WebRTC also leaves pictures out where the way, or the chosen bitrate, is too narrow for them.
      if (behind(sent, wanted)) return limit === 'bandwidth' ? 'narrow' : 'device';
    }
    if (behind(decoded, came)) return 'here';
    // Counted when decoded, so a slow decoder makes bunches too. Longer than a picture of 60 a second lasts, with some room: decoders count waiting as well.
    const slow = ms('decodeMs') > 20;
    if (unseen) return !slow && here.filter(row => row.bunched).length > 1 ? 'bunched' : 'here';
    if (slow && ms('bufferMs') > 100) return 'here';
    // More than two pictures of 60 a second at once in the encoder.
    if (fresh && mean(device.map(row => row.encodeMs)) > 40) return 'device';
    if ((ms('trip') ?? 0) / 2 + (mean(device.map(row => row.waitMs)) ?? 0) + (ms('bufferMs') ?? 0) > 150) return 'network';
    if (!fresh) return device.length ? undefined : 'untold';
    const screen = sum(device, 'screen');
    return Math.max(came, screen) < 15 ? 'still' : screen < 2.5 * Math.min(device[2].most || 60, 60) ? 'few' : 'even';
  };

  /** What to show. A verdict other than silence has to hold for two seconds. */
  const view = now => {
    const next = judge(now);
    if (next === 'silent' || next === once || said === undefined) said = next;
    once = next;
    const phone = now - (device.at(-1)?.at ?? -Infinity) < 2500 ? device.at(-1) : {}, mine = said === 'silent' ? { came: 0 } : here.at(-1) ?? {};
    return { slow: said, ...phone, ...mine, gap };
  };
  return { hear, awake, second, view };
}
