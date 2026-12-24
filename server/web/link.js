// The connection to one host: proves both keys, then opens WebRTC. No interface here.
const text = new TextEncoder();
export const b64 = bytes => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
export const unb64 = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
const sha256 = bytes => crypto.subtle.digest('SHA-256', bytes);
const ec = { name: 'ECDSA', namedCurve: 'P-256' };
const signing = { name: 'ECDSA', hash: 'SHA-256' };

async function hostId(spki) {
  const alphabet = 'abcdefghijklmnopqrstuvwxyz234567';
  let bits = '';
  for (const byte of new Uint8Array(await sha256(spki))) bits += byte.toString(2).padStart(8, '0');
  return bits.slice(0, 130).match(/.{5}/g).map(five => alphabet[parseInt(five, 2)]).join('');
}

function database(mode, use) {
  return new Promise((resolve, reject) => {
    const open = indexedDB.open('akebono', 1);
    open.onupgradeneeded = () => { open.result.createObjectStore('keys'); open.result.createObjectStore('hosts', { keyPath: 'id' }); };
    open.onerror = () => reject(open.error);
    open.onsuccess = () => {
      const tx = open.result.transaction(['keys', 'hosts'], mode);
      const request = use(tx);
      tx.oncomplete = () => { open.result.close(); resolve(request?.result); };
      tx.onerror = () => reject(tx.error);
    };
  });
}
export const hosts = {
  all: () => database('readonly', tx => tx.objectStore('hosts').getAll()),
  put: host => database('readwrite', tx => tx.objectStore('hosts').put(host)),
  remove: id => database('readwrite', tx => tx.objectStore('hosts').delete(id)),
};

// The private key is created unexportable and stays in this browser.
async function identity() {
  let pair = await database('readonly', tx => tx.objectStore('keys').get('viewer'));
  if (!pair) {
    pair = await crypto.subtle.generateKey(ec, false, ['sign', 'verify']);
    await database('readwrite', tx => tx.objectStore('keys').put(pair, 'viewer'));
  }
  return { pair, key: b64(await crypto.subtle.exportKey('spki', pair.publicKey)) };
}

function deviceName() {
  const ua = navigator.userAgent;
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
  const system = /iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) ? 'iPad' : /Android/.test(ua) ? 'Android' : /Mac OS/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : '';
  return system ? `${browser} · ${system}` : browser;
}

/** Events: wait, live, state, lost, and closed with a reason. */
export class Link extends EventTarget {
  constructor(host, secret, { relayOnly = false } = {}) {
    super();
    this.host = host;
    this.secret = secret;
    this.relayOnly = relayOnly;
    this.stream = new MediaStream();
    this.done = false;
    this.start().catch(() => this.close('failed'));
  }

  say(type, detail) { this.dispatchEvent(new CustomEvent(type, { detail })); }

  async start() {
    const me = await identity();
    const nonce = b64(crypto.getRandomValues(new Uint8Array(16)));
    const ws = this.ws = new WebSocket(`${location.origin.replace(/^http/, 'ws')}/ws`);
    const send = body => ws.send(JSON.stringify({ t: 'msg', body }));
    let hostKey, hostNonce, work = Promise.resolve();
    ws.onclose = () => { if (!this.live) this.close(this.reason ?? 'offline'); };
    ws.onmessage = event => { work = work.then(() => this.done || handle(JSON.parse(event.data))).catch(() => this.close('failed')); };

    const signed = async (label, ...parts) => b64(await crypto.subtle.sign(signing, me.pair.privateKey, text.encode([label, ...parts].join('\n'))));
    const proven = (sig, label, ...parts) => crypto.subtle.verify(signing, hostKey, unb64(sig), text.encode([label, ...parts].join('\n')));
    const digest = async sdp => b64(await sha256(text.encode(sdp)));

    const handle = async message => {
      if (message.t === 'nonce') return ws.send(JSON.stringify({ t: 'viewer', host: this.host, key: me.key, sig: await signed('akebono-viewer-v1', message.nonce, this.host) }));
      if (['offline', 'busy', 'unpaired', 'host-gone'].includes(message.t)) {
        this.reason = message.t === 'host-gone' ? 'offline' : message.t === 'unpaired' && this.secret ? 'expired' : message.t;
        return this.live || this.close(this.reason);
      }
      if (message.t === 'ready') return send({ k: 'hello', key: me.key, nonce });
      // The host knows us, so the server lends the relay. Only from here on are addresses looked up and sent.
      if (message.t === 'ice') {
        this.pc.setConfiguration({ ...this.pc.getConfiguration(), iceServers: message.ice });
        return this.pc.setLocalDescription(this.offered);
      }
      const body = message.body;
      if (body.k === 'challenge') {
        const spki = unb64(body.key);
        // The address is the hash of the key, so the server cannot substitute its own.
        if (await hostId(spki) !== this.host) return this.close('proof');
        hostKey = await crypto.subtle.importKey('spki', spki, ec, false, ['verify']);
        hostNonce = body.nonce;
        if (!await proven(body.sig, 'akebono-challenge-v1', nonce, hostNonce, me.key)) return this.close('proof');
        const sdp = await this.offer(send);
        const offer = { k: 'offer', sdp, name: deviceName(), sig: await signed('akebono-offer-v1', hostNonce, nonce, this.host, await digest(sdp)) };
        if (this.secret) {
          const mac = await crypto.subtle.importKey('raw', unb64(this.secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
          offer.pair = b64(await crypto.subtle.sign('HMAC', mac, text.encode(`akebono-pair-v1\n${hostNonce}\n${me.key}`)));
        }
        send(offer);
      } else if (body.k === 'wait') this.say('wait');
      else if (body.k === 'refused') this.close(body.why);
      else if (body.k === 'answer') {
        if (!hostKey || !await proven(body.sig, 'akebono-answer-v1', nonce, hostNonce, me.key, await digest(body.sdp))) return this.close('proof');
        await this.pc.setRemoteDescription({ type: 'answer', sdp: body.sdp });
        this.answered = true;
        for (const c of this.early.splice(0)) await this.pc.addIceCandidate(c);
      } else if (body.k === 'ice') {
        if (this.answered) await this.pc.addIceCandidate(body.c); else this.early.push(body.c);
      }
    };
  }

  async offer(send) {
    this.early = [];
    const pc = this.pc = new RTCPeerConnection({ bundlePolicy: 'max-bundle', iceTransportPolicy: this.relayOnly ? 'relay' : 'all' });
    pc.onicecandidate = ({ candidate }) => {
      if (candidate?.candidate) send({ k: 'ice', c: candidate.toJSON() });
    };
    pc.ontrack = ({ track, receiver }) => {
      // Show each frame as soon as it can be decoded.
      if ('jitterBufferTarget' in receiver) receiver.jitterBufferTarget = 0;
      this.stream.addTrack(track);
    };
    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'connected') this.up();
      this.lost = pc.connectionState === 'disconnected';
      if (this.lost) { this.say('lost'); this.recover(pc); }
      if (pc.connectionState === 'failed') this.close(this.live ? 'lost' : 'failed');
    };
    pc.addTransceiver('video', { direction: 'recvonly' });
    pc.addTransceiver('audio', { direction: 'recvonly' });
    this.order = 0;
    this.act = pc.createDataChannel('act');
    this.move = pc.createDataChannel('move', { ordered: false, maxRetransmits: 0 });
    this.act.onmessage = ({ data }) => { const m = JSON.parse(data); if (m.k === 'state') this.say('state', m); };
    this.act.onopen = () => this.act.send('{"k":"ping"}');
    this.act.onclose = () => this.close('lost');
    this.offered = await pc.createOffer();
    return this.offered.sdp;
  }

  up() { this.live = true; this.say('live'); }

  // Chromium finds its connection again when the network returns. Firefox may receive again but stay disconnected and answer
  // nothing, so that its picture stands still for good: then a new connection takes its place.
  async recover(pc) {
    const received = async () => { let n = 0; (await pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp') n += s.packetsReceived ?? 0; }); return n; };
    let before = await received(), growing = 0;
    while (this.lost && !this.done && growing < 3) {
      await new Promise(resolve => setTimeout(resolve, 500));
      const now = await received();
      growing = now > before ? growing + 1 : 0;
      before = now;
    }
    if (this.lost) this.close('lost');
  }

  // Presses and releases must arrive; a lost movement is replaced by the next.
  send(message) {
    // The host types at most 4000 UTF-16 units of one message. A piece never ends inside a surrogate pair.
    if (message.k === 'text' && message.s?.length > 4000) {
      for (const s of message.s.match(/.{1,2000}/gsu)) this.send({ ...message, s });
      return;
    }
    const channel = message.k === 'm' ? this.move : this.act;
    if (channel?.readyState !== 'open' || (message.k === 'm' && channel.bufferedAmount > 4096)) return;
    if (channel === this.move || message.k === 'timing') return channel.send(JSON.stringify(message));
    const action = { ...message, order: this.order + 1 };
    channel.send(JSON.stringify(action));
    this.order = action.order;
    // Space the copy out so SCTP need not bundle it in the original datagram.
    // Only a missing next action can be delivered by the unordered channel.
    if (['d', 'u', 'x'].includes(action.k)) setTimeout(() => {
      if (this.move.readyState === 'open' && this.move.bufferedAmount === 0) {
        this.move.send(JSON.stringify({ k: 'copy', action }));
      }
    }, 8);
  }

  /** How many pictures have been decoded. */
  async decoded() {
    let n = 0;
    (await this.pc.getStats()).forEach(s => { if (s.type === 'inbound-rtp' && s.kind === 'video') n = s.framesDecoded ?? 0; });
    return n;
  }

  async path() {
    const stats = await this.pc.getStats();
    let pair;
    stats.forEach(s => { if (s.type === 'transport' && s.selectedCandidatePairId) pair = stats.get(s.selectedCandidatePairId); });
    if (!pair) stats.forEach(s => { if (s.type === 'candidate-pair' && s.nominated && s.state === 'succeeded') pair = s; });
    if (!pair) return null;
    const local = stats.get(pair.localCandidateId), remote = stats.get(pair.remoteCandidateId);
    return { relayed: local?.candidateType === 'relay' || remote?.candidateType === 'relay', rtt: pair.currentRoundTripTime * 1000, local, remote };
  }

  close(reason) {
    if (this.done) return;
    this.done = true;
    this.ws?.close();
    this.pc?.close();
    this.say('closed', reason);
  }
}
