// A narrow direct line: the browser announces this socket instead of its own; the device's packets go on at NARROW Mbit/s, with a 250 ms buffer.
// HOLD: like Wi-Fi in use, nothing passes for up to that many ms, two or three times a second.
// LAN is this machine's own address, where the browser listens. For game.mjs with an emulator on the same machine.
import dgram from 'node:dgram';
export async function narrow(page) {
  // SWING: that many Mbit/s for 2 of every 6 seconds.
  const swing = +(process.env.SWING ?? process.env.NARROW);
  const speed = () => (performance.now() % 6000 < 2000 ? swing : +process.env.NARROW) * 1e6 / 8, front = dgram.createSocket('udp4');
  const count = { passed: 0, dropped: 0, bytes: 0, waits: [] }; let browser, device, free = 0, held = 0;
  const hold = +(process.env.HOLD ?? 0);
  if (hold) (function stall() { free = Math.max(free, performance.now() + Math.random() * hold); setTimeout(stall, 200 + Math.random() * 400).unref(); })();
  front.on('message', (data, from) => {
    if (browser && from.port === browser.port) { if (device) front.send(data, device.port, device.address); return; }
    device = from; if (!browser) return;
    const now = performance.now(), rate = speed();
    if (held + data.length > rate * .25) { count.dropped++; return; }
    held += data.length; free = Math.max(free, now) + data.length / rate * 1000; count.passed++; count.bytes += data.length;
    const go = () => { const left = free0 - performance.now(); if (left > .5) return void setTimeout(go, left); held -= data.length; front.send(data, browser.port, browser.address); };
    const free0 = free; if (count.passed % 50 === 0) count.waits.push(+(free0 - now).toFixed(0)); go();
  });
  await new Promise(r => front.bind(0, r));
  await page.exposeFunction('narrowTo', port => { browser ??= { port, address: process.env.LAN }; });
  await page.addInitScript(own => {
    const Native = window.RTCPeerConnection; let used;
    window.RTCPeerConnection = class extends Native {
      set onicecandidate(f) { super.onicecandidate = e => {
        const c = e.candidate; if (!c?.candidate) return f(e);
        const p = c.candidate.split(' ');
        if (used || p[2].toLowerCase() !== 'udp' || p[7] !== 'host' || p[4].includes(':')) return;
        used = true; window.narrowTo(+p[5]); p[4] = '10.0.2.2'; p[5] = String(own);
        f({ candidate: { candidate: p.join(' '), toJSON: () => ({ candidate: p.join(' '), sdpMid: c.sdpMid, sdpMLineIndex: c.sdpMLineIndex, usernameFragment: c.usernameFragment }) } });
      }; }
    };
  }, front.address().port);
  process.on('exit', () => { const w = count.waits.sort((a, b) => a - b); console.error('line', JSON.stringify({ passed: count.passed, dropped: count.dropped, MB: +(count.bytes / 1e6).toFixed(1), waitMedian: w[w.length >> 1], waitP95: w[Math.floor(w.length * .95)] })); });
}
