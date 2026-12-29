// The connection to one host: proves both keys, then opens WebRTC. No interface here.
import { backward, lateness, measured, viewerTiming } from './timing.js';
import { hear, openRoom, roomOf, say as tell } from './relays.js';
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
  remove: id => database('readwrite', tx => { tx.objectStore('keys').delete(`room:${id}`); return tx.objectStore('hosts').delete(id); }),
};
// The room a pairing under way will give. The device keeps it from "Allow" on, so it is noted here before asking: this page may close any moment.
const promised = {
  get: id => database('readonly', tx => tx.objectStore('keys').get(`room:${id}`)),
  put: (id, room) => database('readwrite', tx => tx.objectStore('keys').put(room, `room:${id}`)),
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

/** Events: wait, paired with the room to keep if there is a new one, live, state, flow and second (what the device and this end counted), lost, and closed with a reason. */
export class Link extends EventTarget {
  constructor(host, secret, { relayOnly = false, hold } = {}) {
    super();
    this.host = host;
    this.secret = secret;
    this.relayOnly = relayOnly;
    this.hold = hold; // Unless the address says it, the device does.
    this.stream = new MediaStream();
    this.done = false;
    this.shown = backward();
    this.late = lateness();
    this.start().catch(() => this.close('failed'));
  }

  say(type, detail) { this.dispatchEvent(new CustomEvent(type, { detail })); }

  async start() {
    const me = await identity(), nonce = b64(crypto.getRandomValues(new Uint8Array(16)));
    const known = (await hosts.all()).find(host => host.id === this.host), next = await promised.get(this.host);
    // A link's own room, the one kept from an earlier pairing, and one whose pairing was cut short. A used link's room is empty, and so is a removed viewer's.
    const lanes = [];
    const lane = async (room, kept, asks) => { const box = await openRoom(room), peer = b64(crypto.getRandomValues(new Uint8Array(12))); lanes.push({ ...box, peer, kept, asks, to: await box.topic('host'), from: await box.topic(peer) }); };
    if (this.secret) await lane(await roomOf(unb64(this.secret)), b64(await roomOf(unb64(this.secret), me.key)), true);
    if (known?.room) await lane(unb64(known.room));
    if (next && next !== known?.room) await lane(unb64(next), next);
    if (!lanes.length) return this.close('unpaired');
    if (this.done) return;
    let mine, hostKey, hostNonce, work = Promise.resolve(), waiting = [];
    const say = async (lane, bodies) => { const { to, peer, seal } = lane; await tell(to, await seal(to, { p: peer, b: bodies })); };
    // Addresses are found in bursts; one message carries a burst.
    const send = this.post = body => { if (waiting.push(body) === 1) setTimeout(() => say(mine, waiting.splice(0)).catch(() => {}), body.k === 'ice' ? 60 : 0); };
    this.leave = hear(lanes.map(lane => lane.from), (topic, sealed) => {
      const lane = lanes.find(lane => lane.from === topic);
      work = work.then(async () => {
        if (this.done || (mine && mine !== lane)) return;
        let bodies;
        try { bodies = (await lane.unseal(topic, sealed)).b; } catch { return; } // Not from the device.
        for (const body of bodies) if (!this.done) await handle(body, lane);
      }).catch(() => this.close('failed'));
    }, known?.relays);
    this.reached = () => mine;
    const signed = async (label, ...parts) => b64(await crypto.subtle.sign(signing, me.pair.privateKey, text.encode([label, ...parts].join('\n'))));
    const proven = (sig, label, ...parts) => crypto.subtle.verify(signing, hostKey, unb64(sig), text.encode([label, ...parts].join('\n')));
    const digest = async sdp => b64(await sha256(text.encode(sdp)));

    const handle = async (body, lane) => {
      if (body.k === 'challenge') {
        if (mine) return; // Our greeting was repeated, and so was the reply.
        const spki = unb64(body.key);
        // The address is the hash of the key, so nobody on the way can substitute their own.
        if (await hostId(spki) !== this.host) return this.close('proof');
        hostKey = await crypto.subtle.importKey('spki', spki, ec, false, ['verify']);
        hostNonce = body.nonce;
        if (!await proven(body.sig, 'akebono-challenge-v1', nonce, hostNonce, me.key)) return this.close('proof');
        mine = lane;
        this.kept = lane.kept;
        this.hold = Math.min(500, Math.max(0, +(this.hold ?? body.hold) || 0));
        const sdp = await this.offer(send);
        const offer = { k: 'offer', sdp, name: deviceName(), sig: await signed('akebono-offer-v1', hostNonce, nonce, this.host, await digest(sdp)) };
        if (lane.asks) {
          await promised.put(this.host, lane.kept);
          const mac = await crypto.subtle.importKey('raw', unb64(this.secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
          offer.pair = b64(await crypto.subtle.sign('HMAC', mac, text.encode(`akebono-pair-v1\n${hostNonce}\n${me.key}`)));
        }
        send(offer);
        this.within(15000);
      } else if (body.k === 'refused') this.close(body.why);
      else if (!mine) return;
      else if (body.k === 'wait' && !this.answered) { this.within(330000); this.say('wait'); }
      // The host knows us and lends its relay, if it has one. Only from here on are addresses looked up and sent.
      else if (body.k === 'servers') {
        if (!await proven(body.sig, 'akebono-servers-v1', nonce, hostNonce, me.key, await digest(body.ice))) return this.close('proof');
        this.pc.setConfiguration({ ...this.pc.getConfiguration(), iceServers: JSON.parse(body.ice) });
        await this.pc.setLocalDescription(this.offered);
      } else if (body.k === 'answer' && !this.answered) {
        if (!await proven(body.sig, 'akebono-answer-v1', nonce, hostNonce, me.key, await digest(body.sdp))) return this.close('proof');
        this.within(30000, 'failed'); // Where none of the device's addresses arrive, WebRTC itself never gives up.
        this.say('paired', this.kept); // Now, not once connected: the link is used up either way.
        await this.pc.setRemoteDescription({ type: 'answer', sdp: body.sdp });
        this.answered = true;
        for (const c of this.early.splice(0)) await this.pc.addIceCandidate(c);
      } else if (body.k === 'ice') {
        if (this.answered) await this.pc.addIceCandidate(body.c); else this.early.push(body.c);
      }
    };

    // Said again until it is heard: a relay may still be connecting, and keeps nothing for later.
    this.within(12000, this.secret && !known?.room && !next ? 'expired' : 'offline');
    for (let i = 0; i < 5 && !mine && !this.done; i++) {
      for (const lane of lanes) await say(lane, [{ k: 'hello', key: me.key, nonce }]);
      await new Promise(resolve => setTimeout(resolve, 2500));
    }
  }

  /** Gives up unless the host gets further in time. */
  within(ms, reason = 'offline') { clearTimeout(this.timer); if (!this.done) this.timer = setTimeout(() => this.close(reason), ms); }

  async offer(send) {
    this.early = [];
    const pc = this.pc = new RTCPeerConnection({ bundlePolicy: 'max-bundle', iceTransportPolicy: this.relayOnly ? 'relay' : 'all' });
    pc.onicecandidate = ({ candidate }) => {
      if (candidate?.candidate) send({ k: 'ice', c: candidate.toJSON() });
    };
    pc.ontrack = ({ track, receiver }) => {
      // Show each frame as soon as it can be decoded, or keep it for as long as asked, to show it on its beat.
      if ('jitterBufferTarget' in receiver) receiver.jitterBufferTarget = this.hold;
      this.stream.addTrack(track);
    };
    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'connected') this.up();
      this.lost = pc.connectionState === 'disconnected';
      if (this.lost) { this.say('lost'); this.recover(pc); }
      if (pc.connectionState === 'failed') this.close(this.live ? 'lost' : 'failed');
    };
    const picture = pc.addTransceiver('video', { direction: 'recvonly' });
    // The device asks browsers to show each picture at once, and that would win over the time asked for here. So then do not hear it.
    if (this.hold) picture.setHeaderExtensionsToNegotiate?.(picture.getHeaderExtensionsToNegotiate().map(e => e.uri.endsWith('/playout-delay') ? { ...e, direction: 'stopped' } : e));
    if (sessionStorage.plain) picture.setCodecPreferences?.(RTCRtpReceiver.getCapabilities('video').codecs.filter(c => c.mimeType !== 'video/H265'));
    pc.addTransceiver('audio', { direction: 'recvonly' });
    this.order = 0;
    this.act = pc.createDataChannel('act');
    this.move = pc.createDataChannel('move', { ordered: false, maxRetransmits: 0 });
    this.act.onmessage = ({ data }) => {
      const m = JSON.parse(data);
      if (m.k === 'flow' && Number.isSafeInteger(m.index)) this.sample = m.index;
      if (m.k === 'state' || m.k === 'flow') this.say(m.k, m);
    };
    this.act.onopen = () => this.act.send('{"k":"ping"}');
    this.act.onclose = () => this.close('lost');
    this.offered = await pc.createOffer();
    return this.offered.sdp;
  }

  // Also when a connection comes back by itself. What counts and reports goes on through that, and must not run twice.
  up() { clearTimeout(this.timer); const again = this.live; this.live = true; this.say('live'); if (!again) { this.report(); this.check(); } }

  // A browser offers H.265 because its graphics chip says it can. Where pictures come and none can be shown, this tab does without.
  async check() {
    await new Promise(resolve => setTimeout(resolve, 4000));
    if (this.done || sessionStorage.plain) return;
    const stats = await this.pc.getStats();
    stats.forEach(s => {
      if (s.type !== 'inbound-rtp' || s.kind !== 'video' || s.framesDecoded || !(s.framesReceived > 20) || stats.get(s.codecId)?.mimeType !== 'video/H265') return;
      sessionStorage.plain = 1;
      this.close('lost');
    });
  }

  // The device keeps what this end measured beside its own, for "Copy all measurements". It says nothing of what the picture shows.
  async report() {
    const began = performance.now();
    let before, each = [];
    while (!this.done) {
      await new Promise(resolve => setTimeout(resolve, 1000));
      const v = await viewerTiming(this.pc).catch(() => null);
      if (!v || this.done) continue;
      v.presented = this.presented;
      const index = this.sample;
      const trip = (await this.path().catch(() => null))?.rtt;
      this.say('second', { ...v, of: this, trip, hold: this.hold });
      if (v.framesDecoded) this.late(v, trip);
      if (before) {
        each.push(measured(before, v, index));
        if (each.length > 10) each.shift();
      }
      before = v;
      if (each.length < 5 || this.act?.readyState !== 'open') continue;
      const mean = (total, count) => count ? Math.round(10000 * total / count) / 10 : undefined;
      this.act.send(JSON.stringify({ k: 'seen', frames: v.framesDecoded, dropped: v.framesDropped, freezes: v.freezeCount, lost: v.packetsLost, keys: v.keyFramesDecoded, back: this.shown(),
        delayMs: this.late(), each: each.splice(0),
        bufferMs: mean(v.jitterBufferDelay, v.jitterBufferEmittedCount), decodeMs: mean(v.totalDecodeTime, v.framesDecoded),
        perSecond: Math.round(v.framesDecoded / ((performance.now() - began) / 1000)), decoder: v.decoderImplementation, hardware: v.powerEfficientDecoder }));
    }
  }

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
    clearTimeout(this.timer);
    if (!this.live && this.reached?.()) this.post({ k: 'bye' });
    this.leave?.();
    this.pc?.close();
    this.say('closed', reason);
  }
}
