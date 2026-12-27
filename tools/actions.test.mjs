import assert from 'node:assert/strict';
import test from 'node:test';
globalThis.location = { search: '' };
const { Link } = await import('../web/link.js');

test('only presses and releases take a second path, preserving reliable action order', async () => {
  const act = [], move = [];
  const channel = log => ({ readyState: 'open', bufferedAmount: 0, send: raw => log.push(JSON.parse(raw)) });
  const link = { act: channel(act), move: channel(move), order: 0 };
  for (const k of ['d', 'm', 'u', 'text', 'timing', 'x']) Link.prototype.send.call(link, { k });
  assert.deepEqual(act.map(a => a.order), [1, 2, 3, undefined, 4]);
  assert.deepEqual(move, [{ k: 'm' }]);
  await new Promise(resolve => setTimeout(resolve, 20));
  assert.deepEqual(move.slice(1), [act[0], act[1], act[4]].map(action => ({ k: 'copy', action })));
});

test('movement congestion cannot block a reliable press or enqueue its optional copy', async () => {
  const act = [], move = [];
  const link = {
    act: { readyState: 'open', send: raw => act.push(JSON.parse(raw)) },
    move: { readyState: 'open', bufferedAmount: 5000, send: raw => move.push(raw) },
    order: 0,
  };
  Link.prototype.send.call(link, { k: 'd' });
  await new Promise(resolve => setTimeout(resolve, 20));
  assert.deepEqual(act, [{ k: 'd', order: 1 }]);
  assert.deepEqual(move, []);
});

test('a long paste is sent in pieces the host types whole', () => {
  const act = [];
  const link = { act: { readyState: 'open', send: raw => act.push(JSON.parse(raw)) }, order: 0, send: Link.prototype.send };
  const pasted = `${'a'.repeat(3999)}\u{1f305}\n${'b'.repeat(1000)}`;
  link.send({ k: 'text', s: pasted });
  // ControlService.type takes the first 4000 UTF-16 units of each message.
  assert.equal(act.map(({ s }) => s.slice(0, 4000)).join(''), pasted);
  assert.ok(act.every(({ s }) => s.isWellFormed()));
  assert.deepEqual(act.map(a => a.order), act.map((_, i) => i + 1));
});

test('a connection that receives but stays disconnected is replaced; a silent or healed one is left alone', async () => {
  const run = async (step, heal) => {
    let packets = 100, reads = 0, closed;
    const link = { lost: true, close: reason => { closed = reason; link.done = true; } };
    const pc = { getStats: async () => { packets += step; if (++reads === heal) link.lost = false; return new Map([['v', { type: 'inbound-rtp', packetsReceived: packets }]]); } };
    const over = Link.prototype.recover.call(link, pc);
    await Promise.race([over, new Promise(resolve => setTimeout(resolve, 2300))]);
    link.done = true;
    return closed;
  };
  assert.deepEqual(await Promise.all([run(5), run(0), run(5, 2)]), ['lost', undefined, undefined]);
});

test('a connection that heals counts and reports once, not twice', () => {
  const calls = [];
  const link = { say: type => calls.push(type), report: () => calls.push('report'), check: () => calls.push('check') };
  Link.prototype.up.call(link); Link.prototype.up.call(link);
  assert.deepEqual(calls, ['live', 'report', 'check', 'live']);
});
