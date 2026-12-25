import assert from 'node:assert/strict';
import test from 'node:test';
import { backward, intervals, hostTiming, splitInput } from '../web/timing.js';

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
