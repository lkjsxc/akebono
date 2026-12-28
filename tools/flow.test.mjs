import assert from 'node:assert/strict';
import test from 'node:test';
import { flow } from '../web/flow.js';

const zero = { arrived: 0, framesReceived: 0, framesDecoded: 0, totalInterFrameDelay: 0, totalSquaredInterFrameDelay: 0, totalDecodeTime: 0, jitterBufferDelay: 0, jitterBufferEmittedCount: 0 };
// Some seconds of both ends. Each entry says how many pictures passed each step.
function run(seconds, speed = flow(), state = { now: 0, total: { ...zero }, past: [], of: 1 }) {
  for (const { decodeMs = 4, bufferMs = 5, hold = 0, sleeps = 1, encodeMs = 12, spread = 2, screen = 60, sent = 60, came = 60, decoded = came, shown = decoded, sound = 50, limit = 'none', tells = true, most = 60, trip = 6, of = state.of } of seconds) {
    state.now += 1000 * sleeps;
    if (of !== state.of) { state.of = of; state.total = { ...zero }; }
    const t = state.total;
    t.arrived += came * 4 + sound; t.framesReceived += came; t.framesDecoded += decoded;
    t.totalDecodeTime += decoded * decodeMs / 1000; t.jitterBufferDelay += decoded * bufferMs / 1000; t.jitterBufferEmittedCount += decoded;
    if (decoded) { t.totalInterFrameDelay += 1; t.totalSquaredInterFrameDelay += decoded * ((1 / decoded) ** 2 + (spread / 1000) ** 2); }
    state.past = [...state.past, screen].slice(-20);
    if (tells) speed.hear({ k: 'flow', screen, sent, limit, encodeMs, most, past: state.past }, state.now - 100);
    speed.second({ ...t, at: state.now, of, hold }, trip, shown ?? undefined, state.now);
    state.view = speed.view(state.now);
  }
  return { ...state.view, speed, state };
}
const times = (n, second) => Array(n).fill(second);

test('names the part that passes on fewer pictures than it gets', () => {
  const slow = second => run(times(6, second)).slow;
  assert.equal(slow({}), 'even');
  assert.equal(slow({ screen: 45, sent: 45, came: 45 }), 'few'); // A game that draws 45 looks the same as a busy device.
  assert.equal(slow({ screen: 45, sent: 41, came: 41, encodeMs: 57 }), 'device');
  assert.equal(slow({ sent: 35, came: 35 }), 'device');
  assert.equal(slow({ sent: 35, came: 35, limit: 'bandwidth' }), 'narrow');
  assert.equal(slow({ came: 40 }), 'network');
  assert.equal(slow({ trip: 400 }), 'network');
  assert.equal(slow({ decoded: 40 }), 'here');
  assert.equal(slow({ shown: 40 }), 'here');
  assert.equal(slow({ shown: 48 }), 'even'); // Browsers do not tell of every picture they show.
  assert.equal(slow({ screen: 1, sent: 1, came: 1 }), 'still');
});

test('pictures that come in bunches are the network’s doing, though not all are seen', () => {
  assert.equal(run(times(6, { shown: 35, spread: 40 })).slow, 'bunched');
  assert.equal(run(times(6, { shown: 35, spread: 40, decodeMs: 30 })).slow, 'here'); // A slow decoder makes bunches too.
  // A line of 4 Mbit/s as measured: the crowd after a wait is more than a screen shows.
  assert.notEqual(run([...times(5, {}), { came: 37, shown: 30 }, { came: 92, shown: 60 }, { came: 75, shown: 59 }, { came: 60, shown: 59 }]).slow, 'here');
});

test('a fast screen on either end is no fault', () => {
  assert.equal(run(times(6, { screen: 120 })).slow, 'even'); // 60 is what the device was asked for.
  assert.equal(run(times(6, { screen: 120, sent: 120, came: 120, most: 120, shown: 60 })).slow, 'even'); // A display of 60 shows half.
});

test('an app that does not report leaves its side open, but this side is still judged', () => {
  assert.equal(run(times(6, { tells: false })).slow, 'untold');
  assert.equal(run(times(6, { tells: false, shown: 30 })).slow, 'here');
  assert.equal(run([...times(6, {}), ...times(4, { tells: false })]).slow, undefined); // It reports, only not now.
});

test('the first pictures of a connection are not judged', () => {
  assert.equal(run([{ came: 20, shown: 5 }, ...times(4, { shown: 30 })]).slow, undefined);
});

test('one odd second changes nothing', () => {
  const { speed, state } = run(times(6, {}));
  assert.equal(run([{ came: 45 }, {}], speed, state).slow, 'even');
});

test('says at once that nothing comes, and afterwards how long and whether the device went on', () => {
  const cut = { came: 0, sound: 0, tells: false };
  const quiet = run([...times(6, {}), ...times(5, cut)]);
  assert.equal(quiet.slow, 'silent');
  assert.equal(quiet.gap, undefined);
  const after = run(times(4, {}), quiet.speed, quiet.state);
  assert.deepEqual([after.gap.seconds, after.gap.known, after.gap.busy], [5, true, true]);
  const stopped = run([...times(6, {}), ...times(5, { ...cut, screen: 0 }), ...times(4, {})]).gap;
  assert.deepEqual([stopped.seconds, stopped.busy], [5, false]);
});

test('a break that ends in another connection is one break', () => {
  const { gap, slow } = run([...times(6, {}), ...times(7, { came: 0, sound: 0, tells: false }), ...times(8, { of: 2 })]);
  assert.deepEqual([gap.seconds, gap.busy, slow], [7, true, 'even']);
});

test('a still, silent device is no break: its sound goes on', () => {
  const { gap, slow } = run([...times(4, {}), ...times(6, { screen: 0, sent: 0, came: 0 })]);
  assert.deepEqual([gap, slow], [undefined, 'still']);
});

test('this side’s own sleep is no break of the network', () => {
  const { gap, slow } = run([...times(6, {}), { sleeps: 10, came: 600 }, ...times(6, {})]);
  assert.deepEqual([gap, slow], [undefined, 'even']);
});

test('a sleep is not added to the break that follows it', () => {
  const none = { came: 0, sound: 0, tells: false };
  const { gap } = run([...times(6, {}), { ...none, sleeps: 10 }, ...times(3, none), ...times(6, {})]);
  assert.equal(gap.seconds, 3);
});

test('a wait the person chose is not the network’s', () => {
  assert.equal(run(times(6, { bufferMs: 200, hold: 200 })).slow, 'even');
  assert.equal(run(times(6, { bufferMs: 200 })).slow, 'network');
});

test('a page that was hidden is not judged by what it showed', () => {
  assert.equal(run([...times(6, {}), ...times(4, { shown: null })]).slow, 'even');
});
