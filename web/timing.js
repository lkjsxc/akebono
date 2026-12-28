// Query only after the picture changes, so collecting stats is off the input path.
export function hostTiming(link, seq) {
  return new Promise(resolve => {
    const sent = performance.now();
    const finish = data => {
      clearTimeout(timeout);
      link.act.removeEventListener('message', receive);
      if (data && Number.isFinite(data.leftMs)) {
        const now = performance.now();
        data.rtt = now - sent - (data.leftMs - data.enteredMs);
        data.offset = (data.enteredMs - sent + data.leftMs - now) / 2;
      }
      resolve(data);
    };
    const receive = event => {
      const data = JSON.parse(event.data);
      if (data.k === 'timing' && data.seq === seq) finish(data);
    };
    const timeout = setTimeout(() => finish(null), 1000);
    link.act.addEventListener('message', receive);
    link.send({ k: 'timing', seq });
  });
}

export async function viewerTiming(pc) {
  const stats = await pc.getStats();
  for (const row of stats.values()) {
    if (row.type !== 'inbound-rtp' || row.kind !== 'video') continue;
    const { decoderImplementation, powerEfficientDecoder, framesDecoded, framesDropped, freezeCount,
      totalFreezesDuration, jitterBufferDelay, jitterBufferEmittedCount, jitterBufferTargetDelay,
      totalDecodeTime, totalProcessingDelay, packetsReceived, packetsLost, nackCount, pliCount, keyFramesDecoded, totalInterFrameDelay, totalSquaredInterFrameDelay } = row;
    const told = stats.get(row.remoteId);
    let arrived = 0; // With the sound.
    for (const any of stats.values()) if (any.type === 'inbound-rtp') arrived += any.packetsReceived ?? 0;
    // The moment played is counted from 1900.
    return { at: row.timestamp, playing: row.estimatedPlayoutTimestamp - 2208988800000, apart: told?.timestamp - told?.remoteTimestamp,
      codec: stats.get(row.codecId)?.mimeType, decoderImplementation, powerEfficientDecoder,
      arrived, framesReceived: row.framesReceived, framesDecoded, framesDropped, freezeCount, totalFreezesDuration, jitterBufferDelay,
      jitterBufferEmittedCount, jitterBufferTargetDelay, totalDecodeTime, totalProcessingDelay,
      packetsReceived, packetsLost, nackCount, pliCount, keyFramesDecoded, totalInterFrameDelay, totalSquaredInterFrameDelay };
  }
}

// Counts pictures that are older than the one shown before them, by the time the device gave them. The number itself starts again after 2^32.
export function backward() {
  let last, back = 0;
  return time => { if (time !== undefined) { if (last !== undefined && (time - last) >>> 0 > 2 ** 31) back++; last = time; } return back; };
}

// How evenly pictures were ready between two readings: how many, the mean time between them, and its spread (standard deviation), in ms.
export function pace(start, end) {
  const count = end.framesDecoded - start.framesDecoded, time = end.totalInterFrameDelay - start.totalInterFrameDelay;
  if (!(count > 0) || !(time >= 0)) return [Math.max(0, count) || 0, 0, 0];
  const mean = time / count, spread = Math.sqrt(Math.max(0, (end.totalSquaredInterFrameDelay - start.totalSquaredInterFrameDelay) / count - mean * mean));
  return [count, Math.round(1000 * mean), Math.round(1000 * spread)];
}

// A row for Speed.kt. The last device sample heard here identifies nearby intervals even when the two histories
// start and finish at different times. It can be stale during a break. The packet count includes sound.
export function measured(start, end, index) {
  const change = key => {
    const n = end[key] - start[key];
    return n >= 0 ? Math.round(n) : undefined;
  };
  return [...pace(start, end), index, ...['at', 'arrived', 'framesReceived', 'presented', 'freezeCount', 'framesDropped'].map(change)];
}

// The time from a picture's capture on the device until it is decoded here, once a second. What a person sees comes 10 to 20 ms later still, which
// drawing takes at both ends (tools/game.mjs, saidMs beside glassMs). The device says now and then what its clock shows, and the browser which
// moment of that clock it plays. The quickest of these messages in the last half minute tells the two clocks apart, but for its own way here: half a
// round trip. Without them there is no answer: some browsers do not say, and none does in the first second or two.
export function lateness() {
  const apart = [];
  let late;
  return (row, trip) => {
    if (row && Number.isFinite(row.playing) && Number.isFinite(row.apart) && Number.isFinite(trip)) {
      apart.push(row.apart); if (apart.length > 30) apart.shift();
      const ms = row.at - row.playing - Math.min(...apart) + trip / 2;
      late = ms >= 0 && ms < 10000 ? Math.round(ms) : undefined;
    }
    return late;
  };
}

// These are means over all frames/packets in the interval, including recovery.
// Missing counters must stay missing. Overlapping intervals must not be added.
export function intervals(start, end) {
  const mean = (from, to, time, count) => {
    const total = to?.[time] - from?.[time], n = to?.[count] - from?.[count];
    if (n > 0 && total >= 0) return Math.round(10000 * total / n) / 10;
  };
  const host = (time, count) => mean(start.host, end.host, time, count);
  const viewer = (time, count) => mean(start.viewer, end.viewer, time, count);
  return {
    encodeMs: host('totalEncodeTime', 'framesEncoded'),
    packetQueueMs: host('totalPacketSendDelay', 'packetsSent'),
    jitterMs: viewer('jitterBufferDelay', 'jitterBufferEmittedCount'),
    jitterTargetMs: viewer('jitterBufferTargetDelay', 'jitterBufferEmittedCount'),
    decodeMs: viewer('totalDecodeTime', 'framesDecoded'),
    receiveToDecodedMs: viewer('totalProcessingDelay', 'framesDecoded'),
  };
}

// A short run can use its least delayed round trip to estimate the clock
// difference. One-way delay still has up to half that RTT of uncertainty.
export function splitInput(taps, probes) {
  const best = probes.filter(p => p?.rtt >= 0).sort((a, b) => a.rtt - b.rtt)[0];
  for (const tap of taps) {
    if (best && Number.isFinite(tap.receivedMs)) {
      tap.toHostMs = Math.round((tap.receivedMs - best.offset - tap.start) * 10) / 10;
    }
    delete tap.receivedMs;
    delete tap.start;
  }
  return best && Math.round(best.rtt * 10) / 10;
}
