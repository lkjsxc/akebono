import assert from 'node:assert/strict';
import test from 'node:test';
import { backward, lateness, pace, measured, intervals, hostTiming, viewerTiming, splitInput } from '../web/timing.js';

test('read the first video and count all inbound packets in one pass, including sound', async () => {
  const stats = new Map();
  for (let i = 0; i < 100; i++) stats.set(i, { type: 'inbound-rtp', kind: 'audio', packetsReceived: 1 });
  stats.set(0, { type: 'outbound-rtp', kind: 'video', packetsReceived: 1000 });
  stats.set(1, { type: 'remote-outbound-rtp', timestamp: 70, remoteTimestamp: 50 });
  stats.set(2, { type: 'codec', mimeType: 'video/H264' });
  stats.set(89, { type: 'inbound-rtp', kind: 'video', packetsReceived: 5, remoteId: 1, codecId: 2 });
  stats.set(90, { type: 'inbound-rtp', kind: 'audio' });
  stats.set(91, { type: 'inbound-rtp', kind: 'video', packetsReceived: 7 });
  let visits = 0, calls = 0;
  stats.values = function* () {
    for (const row of Map.prototype.values.call(this)) { visits++; yield row; }
  };
  const row = await viewerTiming({ getStats: async () => { calls++; return stats; } });
  assert.equal(row.packetsReceived, 5);
  assert.equal(row.arrived, 94 + 5 + 7);
  assert.equal(row.apart, 20);
  assert.equal(row.codec, 'video/H264');
  assert.equal(calls, 1);
  assert.equal(visits, 100);
});

test('video first or last gives the same timing with missing counters and reports', async () => {
  const video = { type: 'inbound-rtp', kind: 'video', timestamp: 12 };
  const audio = { type: 'inbound-rtp', kind: 'audio', packetsReceived: 3 };
  const timing = rows => viewerTiming({ getStats: async () => new Map(rows.entries()) });
  const first = await timing([video, audio]);
  assert.deepEqual(await timing([audio, video]), first);
  assert.equal(first.at, 12);
  assert.equal(first.arrived, 3);
  assert.equal(first.packetsReceived, undefined);
  assert.equal(first.codec, undefined);
  assert.equal(first.apart, NaN);
  assert.equal(first.playing, NaN);
});

test('without inbound video return no timing, and propagate a failed stats request', async () => {
  const stats = new Map([[0, { type: 'inbound-rtp', kind: 'audio', packetsReceived: 1 }]]);
  assert.equal(await viewerTiming({ getStats: async () => stats }), undefined);
  const error = new Error('getStats failed');
  await assert.rejects(viewerTiming({ getStats: async () => { throw error; } }), e => e === error);
});

test('keep empty decoder intervals distinct from silence, counter resets and missing reports', () => {
  const start = { at: 420, arrived: 10, framesReceived: 3, framesDecoded: 0, freezeCount: 2, framesDropped: 2 };
  const end = { ...start, at: 1440, arrived: 65, framesReceived: 5, freezeCount: 3, framesDropped: 1 };
  assert.deepEqual(measured(start, end, 11), [0, 0, 0, 11, 1020, 55, 2, undefined, 1, undefined]);
  assert.deepEqual(measured(end, { ...end, at: 2460 }, 11), [0, 0, 0, 11, 1020, 0, 0, undefined, 0, 0]);
  assert.equal(measured({ ...start, presented: 8 }, { ...end, presented: 68 }, 12)[7], 60);
});

test('use interval deltas and the matching packet, frame or jitter count', () => {
  const start = {
    host: { totalEncodeTime: 1, framesEncoded: 100, totalPacketSendDelay: 2, packetsSent: 200 },
    viewer: { jitterBufferDelay: 1, jitterBufferEmittedCount: 100, totalDecodeTime: 1, framesDecoded: 99 },
  };
  const end = {
    host: { totalEncodeTime: 1.02, framesEncoded: 104, totalPacketSendDelay: 2.04, packetsSent: 220 },
    viewer: { jitterBufferDelay: 1.05, jitterBufferEmittedCount: 105, totalDecodeTime: 1.004, framesDecoded: 103 },
  };
  assert.deepEqual(JSON.parse(JSON.stringify(intervals(start, end))), { encodeMs: 5, packetQueueMs: 2, jitterMs: 10, decodeMs: 1 });
  for (const empty of [intervals(start, start), intervals(end, start), intervals({}, end)]) {
    assert.equal(JSON.stringify(empty), '{}');
  }
});

test('a late timing reply cannot substitute for the next one', async () => {
  const act = new EventTarget();
  const link = { act, send: ({ seq }) => {
    for (const data of [{ k: 'state' }, { k: 'timing', seq: seq - 1 }, { k: 'timing', seq }]) {
      act.dispatchEvent(new MessageEvent('message', { data: JSON.stringify(data) }));
    }
  } };
  assert.deepEqual(await hostTiming(link, 2), { k: 'timing', seq: 2 });
});

test('estimate one-way input delay from the best complete probe', () => {
  const taps = [{ start: 100, receivedMs: 121 }, { start: 300 }];
  assert.equal(splitInput(taps, [null, { offset: 15, rtt: 20 }, { offset: 19, rtt: 3 }]), 3);
  assert.deepEqual(taps, [{ toHostMs: 2 }, {}]);
});

test('counts pictures shown after a later one, also where the number starts again', () => {
  const seen = backward();
  for (const time of [undefined, 100, 200, 200, 300]) assert.equal(seen(time), 0);
  assert.equal(seen(250), 1);
  assert.equal(seen(400), 1);
  const around = backward();
  for (const time of [2 ** 32 - 50, 40, 130]) assert.equal(around(time), 0);
  assert.equal(around(2 ** 32 - 10), 1);
});

test('says how evenly pictures came', () => {
  const at = gaps => ({ framesDecoded: gaps.length, totalInterFrameDelay: gaps.reduce((a, b) => a + b, 0), totalSquaredInterFrameDelay: gaps.reduce((a, b) => a + b * b, 0) });
  const even = Array(60).fill(1 / 60), uneven = [...even, ...Array(30).fill([.008, .026]).flat()];
  assert.deepEqual(pace(at([]), at(even)), [60, 17, 0]);
  assert.deepEqual(pace(at(even), at(uneven)), [60, 17, 9]);
  assert.deepEqual(pace(at(even), at(even)), [0, 0, 0]);
  assert.deepEqual(pace({ framesDecoded: 1 }, { framesDecoded: 61 }), [60, 0, 0]);
});

test('gives the delay from screen to screen across two clocks, and none where the browser does not know', () => {
  const late = lateness();
  assert.equal(late({ at: 1000, playing: NaN, apart: NaN }, 10), undefined);
  // The device's clock is 400 ms behind, and its messages take 5 ms, now and then more.
  assert.equal(late({ at: 5000, playing: 4520, apart: 405 + 30 }, 10), 50);
  assert.equal(late({ at: 6000, playing: 5520, apart: 405 }, 10), 80);
  assert.equal(late({ at: 7000, playing: 6500, apart: 405 + 60 }, 10), 100);
  assert.equal(late(), 100);
});
