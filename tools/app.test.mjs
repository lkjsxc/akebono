import assert from 'node:assert';
import test, { mock } from 'node:test';

// The page without a browser: just enough of one for app.js, link.js and relays.js, and a relay that answers nothing.
const element = () => {
  const own = { style: { setProperty() {} }, classList: { add() {}, remove() {}, toggle() {} }, dataset: {}, hidden: false };
  return Object.assign(own, { querySelectorAll: () => [], querySelector: element, contains: () => false, addEventListener(type, run) { own[type] = run; }, setAttribute() {}, append() {}, blur() {}, focus() {}, replaceChildren(...all) { own.children = all; } });
};
const elements = new Map(), heard = new Map(), said = [];
const $ = id => elements.get(id) ?? elements.set(id, element()).get(id);
$('stage').hidden = true;
globalThis.top = globalThis.self = globalThis;
globalThis.document = { documentElement: {}, getElementById: $, createElement: element, addEventListener() {} };
globalThis.location = { search: '', pathname: '/', hash: '' };
globalThis.history = { replaceState: (_, __, to) => { location.hash = to.includes('#') ? to.slice(to.indexOf('#')) : ''; } };
globalThis.addEventListener = (type, run) => heard.set(type, run);
globalThis.sessionStorage = {};
globalThis.MediaStream = class {};
globalThis.WebSocket = class { readyState = 1; send(m) { m = JSON.parse(m); if (m[0] === 'EVENT') said.push(m[1].tags[0][1]); } };
const stores = { keys: new Map(), hosts: new Map() };
globalThis.indexedDB = { open() {
  const open = { result: { close() {}, transaction() {
    const tx = { objectStore: name => ({
      get: key => ({ result: stores[name].get(key) }), getAll: () => ({ result: [...stores[name].values()] }),
      put: (value, key = value.id) => { stores[name].set(key, value); return {}; }, delete: key => { stores[name].delete(key); return {}; },
    }) };
    setImmediate(() => tx.oncomplete());
    return tx;
  } } };
  setImmediate(() => open.onsuccess());
  return open;
} };
const rest = setTimeout; // The real one: keys and seals take a moment.
mock.timers.enable({ apis: ['setTimeout', 'setInterval'] });
const pass = async ms => { for (let i = 0; i <= ms; i += 250) { await new Promise(done => rest(done, 5)); mock.timers.tick(250); } };

const { b64, Link } = await import('../web/link.js'), { openRoom, roomOf } = await import('../web/relays.js'), { words } = await import('../web/words.js');
const host = 'a'.repeat(26);
stores.hosts.set(host, { id: host, name: 'Phone', seen: 1, room: b64(new Uint8Array(32)) });
globalThis.localStorage = { tucked: '1' };
await import('../web/app.js');
const go = hash => { location.hash = hash; heard.get('hashchange')(); };

test('buttons put away last time are away, and showing or hiding them is remembered', () => {
  assert.equal($('show').hidden, false);
  $('show').onclick();
  assert.deepEqual([$('show').hidden, localStorage.tucked], [true, '']);
  $('dock').click({ target: { closest: () => ({ dataset: { do: 'hide' } }) } });
  assert.deepEqual([$('show').hidden, localStorage.tucked], [false, 1]);
});

test('“All devices” stays, though an attempt was under way', async () => {
  go(`#${host}`);
  await pass(14000); // The first attempt has ended, and the second has begun.
  assert.equal($('title').textContent, words.offline);
  $('action').onclick();
  await pass(30000);
  assert.equal($('title').textContent, words.listTitle);
});

test('a link opened while the device is unreachable is still tried afterwards', async () => {
  const secret = Uint8Array.from({ length: 16 }, (_, i) => i), topic = await (await openRoom(await roomOf(secret))).topic('host');
  go(`#${host}.${b64(secret)}`);
  await pass(12500);
  assert.equal($('title').textContent, words.offline);
  assert(said.includes(topic));
  said.length = 0;
  await pass(3000);
  assert(said.length && said.includes(topic));
});

// What the page says of the speed. The connection is made up, the counting and reporting are the real ones. The clock is stood on by hand.
const other = 'b'.repeat(26), start = Link.prototype.start;
let clock = 1e6, mine, frames;
const live = () => {
  frames = 0;
  mine.pc = { close() {}, getStats: async () => new Map([
    ['V', { type: 'inbound-rtp', kind: 'video', timestamp: clock, packetsReceived: 5 * frames, framesReceived: frames, framesDecoded: frames, totalInterFrameDelay: frames / 60,
      totalSquaredInterFrameDelay: frames / 3600, totalDecodeTime: frames * .004, jitterBufferDelay: 0, jitterBufferEmittedCount: frames }],
    ['T', { type: 'transport', selectedCandidatePairId: 'P' }], ['P', { currentRoundTripTime: .006 }],
  ]) };
  mine.up();
};
const seconds = async (n, { comes = true, tells = comes } = {}) => { for (let i = 0; i < 4 * n; i++) {
  clock += 250;
  if (comes) frames += 15;
  if (tells && i % 4 === 0) mine.say('flow', { k: 'flow', screen: 60, sent: 60, limit: 'none', encodeMs: 12, most: 60, past: Array(20).fill(60) });
  mock.timers.tick(250);
  await new Promise(done => rest(done, 3));
} };
const none = { comes: false };
const open = async host => {
  Link.prototype.start = async function () { mine = this; };
  performance.now = () => clock;
  globalThis.matchMedia = () => ({ matches: false });
  Object.assign($('screen'), { play: async () => {}, videoWidth: 1 });
  $('speed').hidden = false;
  go(`#${host}`);
  await seconds(1, none);
  live();
};
// The device ends it, or WebRTC gives up; the next attempt begins half a second later and takes two.
const again = async () => { mine.close('lost'); await seconds(3, none); live(); };

test('a break that ends in a new connection is remembered; a device that only begins anew made none', async () => {
  await open(host);
  await seconds(8);
  await again();
  await seconds(8);
  assert.equal($('gap').hidden, true);
  await seconds(15, none);
  await again();
  await seconds(8);
  assert.equal($('gap').hidden, false);
  assert.match($('gap').textContent, /about 1[78] s.*so the cause was the network/);
  mine.close('left');
});

test('what one device said is not held against another', async () => {
  await open(host);
  await seconds(8);
  assert.equal($('verdict').textContent, words.slow.even);
  await seconds(5, none);
  await seconds(8);
  assert.equal($('gap').hidden, false);
  mine.close('left');
  await seconds(20, none);
  stores.hosts.set(other, { ...stores.hosts.get(host), id: other });
  await open(other); // An iPhone does not report its side.
  await seconds(8, { tells: false });
  assert.equal($('verdict').textContent, words.slow.untold);
  assert.equal($('gap').hidden, true);
  mine.close('left');
  Link.prototype.start = start;
});
