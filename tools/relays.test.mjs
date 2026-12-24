import assert from 'node:assert';
import test from 'node:test';
globalThis.location = { search: '' };
const { openRoom, roomOf, signer } = await import('../web/relays.js');
const bytes = hex => Uint8Array.from(hex.match(/../g), h => parseInt(h, 16));

test('signs as relays ask: a vector from BIP-340', async () => {
  const { key, sign } = await signer(bytes('B7E151628AED2A6ABF7158809CF4F3C762E7160F38B4DA56A784D9045190CFEF'));
  assert.equal(key, 'dff1d77f2a671c5f36183726db2341be58feae1da2deced843240f7b502ba659');
  assert.equal(await sign(bytes('243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89'), bytes('0'.repeat(63) + '1')),
    '6896bd60eeae296db48a229ff71dfe071bde413e6d43f917dc8dcf8c78de33418906d11ac976abccb20b091292bff4ea897efcb639ea871cfa95f6de339e4b0a');
});

test('only the same room and topic open a message', async () => {
  const link = Uint8Array.from({ length: 16 }, (_, i) => i), room = await openRoom(await roomOf(link, 'viewer')), topic = await room.topic('host');
  assert.equal(topic, '03bf775994e4cd56398834170c326997045783ce7cf1cc4936f20b16eeec072b'); // RoomTest.kt expects the same, and opens a message sealed here.
  const sealed = await room.seal(topic, { p: 'someone-else', b: [{ k: 'あ' }] });
  assert.deepEqual(await room.unseal(topic, sealed), { p: 'someone-else', b: [{ k: 'あ' }] });
  await assert.rejects(room.unseal(await room.topic('someone-else'), sealed));
  await assert.rejects((await openRoom(await roomOf(link, 'other'))).unseal(topic, sealed));
});
