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
      totalDecodeTime, totalProcessingDelay, packetsReceived, packetsLost, nackCount, pliCount, keyFramesDecoded } = row;
    return { codec: stats.get(row.codecId)?.mimeType, decoderImplementation, powerEfficientDecoder,
      framesDecoded, framesDropped, freezeCount, totalFreezesDuration, jitterBufferDelay,
      jitterBufferEmittedCount, jitterBufferTargetDelay, totalDecodeTime, totalProcessingDelay,
      packetsReceived, packetsLost, nackCount, pliCount, keyFramesDecoded };
  }
}

// Counts pictures that are older than the one shown before them, by the time the device gave them. The number itself starts again after 2^32.
export function backward() {
  let last, back = 0;
  return time => { if (time !== undefined) { if (last !== undefined && (time - last) >>> 0 > 2 ** 31) back++; last = time; } return back; };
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
