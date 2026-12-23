// Touch-to-picture delay, seen from this browser: a touch is sent, the host's
// test screen flips between black and white, and the clock stops when the first
// changed frame is due on screen. One clock, so nothing needs synchronising.
export async function measure(link, video, count = 60, gap = 350) {
  const canvas = new OffscreenCanvas(8, 8), context = canvas.getContext('2d', { willReadFrequently: true });
  const bright = () => {
    context.drawImage(video, video.videoWidth * .4, video.videoHeight * .4, video.videoWidth * .2, video.videoHeight * .2, 0, 0, 8, 8);
    const d = context.getImageData(0, 0, 8, 8).data;
    let sum = 0;
    for (let i = 0; i < d.length; i += 4) sum += d[i + 1];
    return sum / 64 > 128;
  };
  const samples = [];
  let missed = 0, stale = 0;
  for (let i = 0; i < count; i++) {
    const before = bright();
    const delay = await new Promise(resolve => {
      let over = false;
      const timer = setTimeout(() => { over = true; resolve(null); }, 2000);
      const look = (now, frame) => {
        if (over) return;
        if (bright() === before) return video.requestVideoFrameCallback(look);
        clearTimeout(timer);
        // A change due before the touch belongs to an earlier one; it says nothing about this one.
        if (frame.expectedDisplayTime < start) { stale++; resolve(null); } else resolve(frame.expectedDisplayTime - start);
      };
      video.requestVideoFrameCallback(look);
      const start = performance.now();
      link.send({ k: 'd', i: 5000 + i, x: .5, y: .5 });
      setTimeout(() => link.send({ k: 'u', i: 5000 + i, x: .5, y: .5 }), 40);
    });
    if (delay === null) missed++; else samples.push(delay);
    await new Promise(r => setTimeout(r, gap + Math.random() * 60)); // Drift across the frame phase.
  }
  const sorted = [...samples].sort((a, b) => a - b), at = q => Math.round(sorted[Math.min(sorted.length - 1, Math.floor(q * sorted.length))] * 10) / 10;
  const path = await link.path();
  const side = c => c && `${c.candidateType}/${c.relayProtocol ?? c.protocol}`;
  return { sent: count, seen: samples.length, missed: missed - stale, stale, median: at(.5), p95: at(.95), worst: at(1), rtt: path?.rtt, relayed: path?.relayed,
    pair: [side(path?.local), side(path?.remote)], size: `${video.videoWidth}x${video.videoHeight}`, samples: samples.map(s => Math.round(s * 10) / 10) };
}

/** The strongest frequency in the host's sound and its level, over about a second. */
export async function hear(link) {
  const audio = new AudioContext();
  await audio.resume();
  const analyser = Object.assign(audio.createAnalyser(), { fftSize: 8192, smoothingTimeConstant: 0 });
  audio.createMediaStreamSource(new MediaStream(link.stream.getAudioTracks())).connect(analyser);
  await new Promise(r => setTimeout(r, 1000));
  const bins = new Float32Array(analyser.frequencyBinCount);
  analyser.getFloatFrequencyData(bins);
  const top = bins.indexOf(Math.max(...bins)), hz = Math.round(top * audio.sampleRate / analyser.fftSize), db = Math.round(bins[top]);
  await audio.close();
  return { hz, db: Number.isFinite(db) ? db : null };
}
