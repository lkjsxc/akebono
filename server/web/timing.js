// Query only after the picture changes, so collecting stats is off the input path.
export function hostTiming(link, seq) {
  return new Promise(resolve => {
    const finish = data => {
      clearTimeout(timeout);
      link.act.removeEventListener('message', receive);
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
      totalDecodeTime, totalProcessingDelay, packetsReceived, packetsLost, nackCount, pliCount } = row;
    return { codec: stats.get(row.codecId)?.mimeType, decoderImplementation, powerEfficientDecoder,
      framesDecoded, framesDropped, freezeCount, totalFreezesDuration, jitterBufferDelay,
      jitterBufferEmittedCount, jitterBufferTargetDelay, totalDecodeTime, totalProcessingDelay,
      packetsReceived, packetsLost, nackCount, pliCount };
  }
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
