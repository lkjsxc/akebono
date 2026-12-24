// A Nostr relay just large enough for akebono's own messages, so that tests need no public one: relay.mjs [PORT]
// It serves web/ too, on the same port. It checks nothing and stores nothing. No dependencies.
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { extname } from 'node:path';
const port = +(process.argv[2] ?? 8080), web = new URL('../web/', import.meta.url);
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.txt': 'text/plain' };
const clients = new Map();
const frame = text => { const b = Buffer.from(text), n = b.length; return Buffer.concat([n < 126 ? Buffer.from([0x81, n]) : n < 65536 ? Buffer.from([0x81, 126, n >> 8, n & 255]) : Buffer.from([0x81, 127, 0, 0, 0, 0, ...[24, 16, 8, 0].map(s => n >>> s & 255)]), b]); };
const say = (socket, message) => socket.write(frame(JSON.stringify(message)));

function hear(socket, [type, a, ...filters]) {
  const topics = clients.get(socket);
  if (type === 'REQ') { topics.set(a, new Set(filters.flatMap(f => f['#x']))); say(socket, ['EOSE', a]); }
  if (type === 'CLOSE') topics.delete(a);
  if (type !== 'EVENT') return;
  const topic = a.tags.find(t => t[0] === 'x')[1];
  for (const [to, all] of clients) for (const [id, wanted] of all) if (wanted.has(topic)) say(to, ['EVENT', id, a]);
  say(socket, ['OK', a.id, true, '']);
}

createServer((request, response) => {
  const path = new URL(request.url, 'http://x').pathname.slice(1) || 'index.html';
  try {
    if (!/^[\w.-]+$/.test(path)) throw 0;
    const body = readFileSync(new URL(path, web));
    response.writeHead(200, { 'content-type': types[extname(path)], 'cache-control': 'no-cache' }).end(body);
  } catch { response.writeHead(404).end(); }
}).on('upgrade', (request, socket) => {
  const accept = createHash('sha1').update(`${request.headers['sec-websocket-key']}258EAFA5-E914-47DA-95CA-C5AB0DC85B11`).digest('base64');
  socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
  clients.set(socket, new Map());
  socket.on('close', () => clients.delete(socket)).on('error', () => {});
  let rest = Buffer.alloc(0), parts = [];
  socket.on('data', data => {
    rest = Buffer.concat([rest, data]);
    while (rest.length >= 6) { // A client's frames are always masked.
      let size = rest[1] & 127, at = 2;
      if (size === 126) { size = rest.readUInt16BE(2); at = 4; } else if (size === 127) { size = rest.readUInt32BE(6); at = 10; }
      if (rest.length < at + 4 + size) return;
      const mask = rest.subarray(at, at + 4), body = Buffer.from(rest.subarray(at + 4, at + 4 + size).map((b, i) => b ^ mask[i & 3])), kind = rest[0] & 15, last = rest[0] & 128;
      rest = rest.subarray(at + 4 + size);
      if (kind === 8) return socket.end();
      if (kind === 9) socket.write(Buffer.concat([Buffer.from([0x8a, body.length]), body]));
      if (kind > 2) continue;
      parts.push(body);
      if (last) { const text = Buffer.concat(parts).toString(); parts = []; try { hear(socket, JSON.parse(text)); } catch {} }
    }
  });
}).listen(port, '127.0.0.1', () => console.log(`http://localhost:${port}`));
