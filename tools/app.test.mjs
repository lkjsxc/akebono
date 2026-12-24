import assert from 'node:assert';
import test, { mock } from 'node:test';

// The page without a browser: just enough of one for app.js, link.js and relays.js, and a relay that answers nothing.
const element = () => {
  const own = { style: { setProperty() {} }, classList: { add() {}, remove() {}, toggle() {} }, dataset: {}, hidden: false };
  return Object.assign(own, { querySelectorAll: () => [], querySelector: element, addEventListener() {}, setAttribute() {}, append() {}, blur() {}, focus() {}, replaceChildren(...all) { own.children = all; } });
};
const elements = new Map(), heard = new Map(), said = [];
const $ = id => elements.get(id) ?? elements.set(id, element()).get(id);
$('stage').hidden = true;
globalThis.top = globalThis.self = globalThis;
globalThis.document = { documentElement: {}, getElementById: $, createElement: element, addEventListener() {} };
globalThis.location = { search: '', pathname: '/', hash: '' };
globalThis.history = { replaceState: (_, __, to) => { location.hash = to.includes('#') ? to.slice(to.indexOf('#')) : ''; } };
globalThis.addEventListener = (type, run) => heard.set(type, run);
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

const { b64 } = await import('../web/link.js'), { openRoom, roomOf } = await import('../web/relays.js'), { words } = await import('../web/words.js');
const host = 'a'.repeat(26);
stores.hosts.set(host, { id: host, name: 'Phone', seen: 1, room: b64(new Uint8Array(32)) });
await import('../web/app.js');
const go = hash => { location.hash = hash; heard.get('hashchange')(); };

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
