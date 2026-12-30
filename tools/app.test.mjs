import assert from 'node:assert';
import test, { mock } from 'node:test';

// The page without a browser: just enough of one for app.js, link.js and relays.js, and a relay that answers nothing.
const element = () => {
  const names = new Set(), classList = { add: n => names.add(n), remove: (...all) => all.forEach(n => names.delete(n)), toggle: (n, on) => on ? names.add(n) : names.delete(n), contains: n => names.has(n) };
  const own = { style: { setProperty() {} }, classList, dataset: {}, hidden: false };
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
globalThis.matchMedia = () => ({ matches: true });
globalThis.MediaStream = class {};
let device; // Hears what the page says, and may answer.
globalThis.WebSocket = class { readyState = 1; send(m) { m = JSON.parse(m); if (m[0] === 'EVENT') { said.push(m[1].tags[0][1]); device?.(this, m[1]); } if (m[0] === 'REQ') this.asked = m[1]; } };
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
  const press = () => $('dock').click({ target: { closest: () => ({ dataset: { do: 'hide' } }) } });
  assert.equal($('stage').classList.contains('tucked'), true);
  press();
  assert.deepEqual([$('stage').classList.contains('tucked'), localStorage.tucked], [false, '']);
  press();
  assert.deepEqual([$('stage').classList.contains('tucked'), localStorage.tucked, $('hint').hidden, $('hint').textContent], [true, 1, false, words.hintRight]);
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

test('an attempt whose device falls silent after its answer ends, and the next one begins', async () => {
  const text = new TextEncoder(), ec = { name: 'ECDSA', namedCurve: 'P-256' }, digest = async bytes => new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  const pair = await crypto.subtle.generateKey(ec, true, ['sign', 'verify']), key = new Uint8Array(await crypto.subtle.exportKey('spki', pair.publicKey));
  const bits = [...await digest(key)].map(n => n.toString(2).padStart(8, '0')).join('');
  const id = bits.slice(0, 130).match(/.{5}/g).map(five => 'abcdefghijklmnopqrstuvwxyz234567'[parseInt(five, 2)]).join('');
  const box = await openRoom(new Uint8Array(32).fill(7)), own = await box.topic('host'), viewers = new Map(), events = new Set();
  const signed = async (...parts) => b64(await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, pair.privateKey, text.encode(parts.join('\n'))));
  let answers = 0;
  device = async (socket, { id: event, tags, content }) => {
    if (tags[0][1] !== own || events.has(event)) return;
    events.add(event);
    const { p, b } = await box.unseal(own, content), topic = await box.topic(p);
    const reply = async body => socket.onmessage({ data: JSON.stringify(['EVENT', socket.asked, { id: `${topic}${body.k}`, tags: [['x', topic]], content: await box.seal(topic, { b: [body] }) }]) });
    for (const m of b) {
      if (m.k === 'hello' && !viewers.has(p)) {
        viewers.set(p, m);
        await reply({ k: 'challenge', key: b64(key), nonce: 'n', hold: 0, sig: await signed('akebono-challenge-v1', m.nonce, 'n', m.key) });
      }
      // Then its network goes, before it could send its addresses.
      if (m.k === 'offer') {
        const { nonce, key } = viewers.get(p);
        await reply({ k: 'answer', sdp: 'answer', sig: await signed('akebono-answer-v1', nonce, 'n', key, b64(await digest(text.encode('answer')))) });
        answers++;
      }
    }
  };
  globalThis.RTCPeerConnection = class {
    connectionState = 'new'; // And so it stays, as in Chromium.
    addTransceiver() { return {}; }
    createDataChannel() { return {}; }
    async createOffer() { return { type: 'offer', sdp: 'offer' }; }
    async setRemoteDescription() {}
    close() {}
  };
  stores.hosts.set(id, { id, name: 'Phone', seen: 1, room: b64(new Uint8Array(32).fill(7)) });
  go(`#${id}`);
  await pass(5000);
  assert.deepEqual([viewers.size, answers, $('title').textContent], [1, 1, words.connecting]);
  await pass(60000);
  assert(viewers.size > 1);
  device = undefined;
  go('');
  stores.hosts.delete(id);
  await pass(500);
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

test('a connection that comes back by itself keeps the picture it shows', async () => {
  let shown = 0;
  Object.defineProperty($('screen'), 'srcObject', { configurable: true, set() { shown++; } });
  await open(host);
  assert.equal(shown, 1);
  mine.say('lost');
  assert.equal($('notice').textContent, words.lost);
  mine.up();
  assert.equal($('notice').hidden, true);
  assert.equal(shown, 1); // Attached again, it would stay black until the device's screen changes.
  mine.close('left');
  delete $('screen').srcObject;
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
