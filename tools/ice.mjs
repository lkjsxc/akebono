// Why a connection does or does not form: ice.mjs URL PROFILE. Prints both ends' candidates and the pairs tried in 9 seconds.
import { createRequire } from 'node:module';
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
const [url, profile] = process.argv.slice(2);
const context = await chromium.launchPersistentContext(profile, { executablePath: process.env.CHROMIUM });
const page = context.pages()[0] ?? await context.newPage();
page.on('console', m => console.log(m.text()));
await page.addInitScript(() => {
  const Real = RTCPeerConnection;
  window.RTCPeerConnection = class extends Real {
    constructor(c) {
      super(c); window.pc = this;
      this.addEventListener('icecandidate', e => e.candidate?.candidate && console.log('viewer', e.candidate.candidate));
      this.addEventListener('icecandidateerror', e => console.log('viewer error', e.url, e.errorCode, e.errorText));
      this.addEventListener('connectionstatechange', () => console.log('state', this.connectionState));
    }
    addIceCandidate(c) { console.log('host  ', c.candidate); return super.addIceCandidate(c); }
  };
});
await page.goto(url);
await page.waitForTimeout(9000);
console.log(await page.evaluate(async () => {
  const s = await pc.getStats(), side = id => { const c = s.get(id); return c ? `${c.candidateType} ${c.address}:${c.port}` : '?'; };
  return [...s.values()].filter(x => x.type === 'candidate-pair').map(p => `${p.state} ${side(p.localCandidateId)} > ${side(p.remoteCandidateId)} sent ${p.requestsSent} got ${p.responsesReceived}`).join('\n');
}));
process.exit(0);
