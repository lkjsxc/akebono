// Finding each other without a server of our own: short messages through public Nostr relays, which pass on "ephemeral" events to whoever listens
// for their topic and need not store them. A relay sees two addresses, a topic and sealed bytes. Relays.kt is the other end.
const text = new TextEncoder();
const query = new URLSearchParams(location.search);
export const known = ['wss://nos.lol', 'wss://relay.primal.net', 'wss://yabu.me', 'wss://nostr.mom', 'wss://offchain.pub', 'wss://relay-jp.nostr.wirednet.jp'];
const KIND = 26712;
const hex = bytes => Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2, '0')).join('');
const b64 = bytes => { let s = ''; for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b); return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); };
const unb64 = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));

// BIP-340 signatures, which relays ask for and browsers lack. The key is made for this page view and protects nothing: what the two ends
// believe is signed and sealed elsewhere. So this need not hide its timing.
const P = 2n ** 256n - 2n ** 32n - 977n, N = 0xfffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141n;
const G = [0x79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798n, 0x483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8n, 1n];
const mod = (a, m = P) => ((a % m) + m) % m;
function inverse(a) { let [r, s, x, y] = [P, mod(a), 0n, 1n]; while (s) { const q = r / s; [r, s, x, y] = [s, r - q * s, y, x - q * y]; } return mod(x); }
function twice([x, y, z]) {
  const a = mod(x * x), b = mod(y * y), c = mod(b * b), d = mod(4n * x * b), e = mod(3n * a), u = mod(e * e - 2n * d);
  return [u, mod(e * (d - u) - 8n * c), mod(2n * y * z)];
}
function plus(p, q) { // q is never p here, and z = 0 stands for nothing.
  if (!p[2]) return q;
  const [x, y, z] = p, zz = mod(z * z), h = mod(q[0] * zz - x), r = mod(q[1] * zz * z - y), hh = mod(h * h), v = mod(x * hh), hhh = mod(h * hh);
  const u = mod(r * r - hhh - 2n * v);
  return [u, mod(r * (v - u) - y * hhh), mod(z * h)];
}
function times(k) {
  let p = [0n, 1n, 0n];
  for (let i = 255n; i >= 0n; i--) { p = twice(p); if (k >> i & 1n) p = plus(p, G); }
  const w = inverse(p[2]), ww = mod(w * w);
  return [mod(p[0] * ww), mod(p[1] * ww * w)];
}
const bytes32 = n => Uint8Array.from(n.toString(16).padStart(64, '0').match(/../g), h => parseInt(h, 16));
const number = bytes => BigInt(`0x${hex(bytes)}`);
const join = (...parts) => Uint8Array.from(parts.flatMap(p => [...p]));
const sha256 = async bytes => new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
const tagged = async (tag, ...parts) => { const t = await sha256(text.encode(tag)); return sha256(join(t, t, ...parts)); };
export async function signer(secret = crypto.getRandomValues(new Uint8Array(32))) {
  const d0 = number(secret) % N, [px, py] = times(d0), d = py & 1n ? N - d0 : d0, own = bytes32(px);
  return { key: hex(own), sign: async (message, aux = crypto.getRandomValues(new Uint8Array(32))) => {
    const mask = await tagged('BIP0340/aux', aux), t = bytes32(d).map((b, i) => b ^ mask[i]);
    const k0 = number(await tagged('BIP0340/nonce', t, own, message)) % N, [rx, ry] = times(k0), k = ry & 1n ? N - k0 : k0;
    const e = number(await tagged('BIP0340/challenge', bytes32(rx), own, message)) % N;
    return hex(join(bytes32(rx), bytes32((k + e * d) % N)));
  } };
}

async function hmac(key, message) {
  const k = await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', k, text.encode(message)));
}
/** Where a link's holders meet, or with a viewer's key the place that viewer keeps after pairing. Only the two ends can derive it. */
export const roomOf = (secret, viewerKey = '') => hmac(secret, `akebono-room-v1\n${viewerKey}`);

/** Seals messages with the room's key, and names its topics. */
export async function openRoom(room) {
  const key = await crypto.subtle.importKey('raw', await hmac(room, 'akebono-seal-v1'), 'AES-GCM', false, ['encrypt', 'decrypt']);
  const through = (stream, bytes) => new Response(new Blob([bytes]).stream().pipeThrough(stream)).arrayBuffer();
  const use = (iv, topic) => ({ name: 'AES-GCM', iv, additionalData: text.encode(topic) });
  return {
    topic: async who => hex(await hmac(room, `akebono-topic-v1\n${who}`)),
    seal: async (topic, message) => {
      const iv = crypto.getRandomValues(new Uint8Array(12)), plain = await through(new CompressionStream('deflate'), text.encode(JSON.stringify(message)));
      return b64(join(iv, new Uint8Array(await crypto.subtle.encrypt(use(iv, topic), key, plain))));
    },
    unseal: async (topic, sealed) => {
      const bytes = unb64(sealed), plain = await crypto.subtle.decrypt(use(bytes.slice(0, 12), topic), key, bytes.slice(12));
      return JSON.parse(new TextDecoder().decode(await through(new DecompressionStream('deflate'), plain)));
    },
  };
}

// One set of connections for the page, so that reconnecting to a device need not wait for them again.
const sockets = new Map(), listeners = new Map();
let me;
function connect(url) {
  if (sockets.has(url)) return;
  let ws;
  try { ws = new WebSocket(url); } catch { return; }
  const relay = { ws, waiting: [] };
  sockets.set(url, relay);
  ws.onopen = () => { for (const [id, { topics }] of listeners) ws.send(listen(id, topics)); for (const m of relay.waiting.splice(0)) ws.send(m); };
  ws.onclose = () => { sockets.delete(url); if (listeners.size) setTimeout(() => listeners.size && connect(url), 3000); };
  ws.onmessage = ({ data }) => {
    let m;
    try { m = JSON.parse(data); } catch { return; }
    const to = m[0] === 'EVENT' && listeners.get(m[1]), event = m[2];
    if (!to || to.seen.has(event?.id)) return;
    to.seen.add(event.id);
    const topic = event.tags?.find(t => t[0] === 'x')?.[1];
    if (to.topics.includes(topic)) to.heard(topic, event.content);
  };
}
const listen = (id, topics) => JSON.stringify(['REQ', id, { kinds: [KIND], '#x': topics, limit: 0 }]);
const tell = message => { for (const { ws, waiting } of sockets.values()) if (ws.readyState === 1) ws.send(message); else waiting.push(message); };

/** Hears what is said on these topics until the returned function is called. more: relays the device named when it was last connected. */
export function hear(topics, heard, more = []) {
  const id = hex(crypto.getRandomValues(new Uint8Array(8)));
  listeners.set(id, { topics, heard, seen: new Set() });
  tell(listen(id, topics));
  const urls = query.get('relays')?.split(',') ?? [...known, ...more.filter(url => /^wss:\/\/[\w.-]+(:\d+)?(\/[\w./-]*)?$/.test(url)).slice(0, 4)];
  for (const url of new Set(urls)) connect(url);
  return () => { listeners.delete(id); tell(JSON.stringify(['CLOSE', id])); };
}

export async function say(topic, content) {
  const { key, sign } = await (me ??= signer());
  const at = Math.floor(Date.now() / 1000), tags = [['x', topic]];
  const id = await sha256(text.encode(JSON.stringify([0, key, at, KIND, tags, content])));
  tell(JSON.stringify(['EVENT', { id: hex(id), pubkey: key, created_at: at, kind: KIND, tags, content, sig: await sign(id) }]));
}
