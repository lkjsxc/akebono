import { flow } from './flow.js';
import { hosts, Link } from './link.js';
import { words } from './words.js';

// Nobody else's page may hold this one.
if (top !== self) throw new Error('akebono does not run inside another page');

const $ = id => document.getElementById(id);
const video = $('screen'), glass = $('glass'), keys = $('keys');
const query = new URLSearchParams(location.search);
let link, retry, attempt = 0, state = {}, current, painted = 0;
let speed = flow();
// Browsers do not tell a hidden page of its pictures.
let away = document.hidden;
document.addEventListener('visibilitychange', () => { away = true; });

for (const button of $('dock').querySelectorAll('button')) {
  button.title = button.querySelector('span').textContent = words[button.dataset.do];
}

function door(name, rise, { action, run, quiet, devices = [], steps = [] } = {}) {
  $('door').hidden = false;
  $('stage').hidden = true;
  $('title').textContent = words[name] ?? words[`${name}Title`];
  $('detail').textContent = words[`${name}Detail`];
  $('sky').style.setProperty('--rise', rise);
  $('action').hidden = !action;
  $('action').textContent = action ?? '';
  $('action').className = quiet ? 'quiet' : '';
  $('action').onclick = run;
  $('devices').replaceChildren(...devices);
  $('steps').hidden = !steps.length;
  $('steps').replaceChildren(...steps.map(step => Object.assign(document.createElement('li'), { textContent: step })));
}

// Whoever turns to something else must not be brought back by the attempt under way, or by the next.
function stop() {
  clearTimeout(retry);
  link?.close('replaced');
}

async function list() {
  stop();
  speed = flow(); // The next device reports for itself, and a wait on this page is no break.
  history.replaceState(null, '', location.pathname + location.search);
  const known = (await hosts.all()).sort((a, b) => b.seen - a.seen);
  const label = host => host.name || words.device;
  // A device names itself, so two of one name are told apart by their addresses.
  const twice = host => known.some(other => other !== host && label(other) === label(host));
  if (!known.length) return door('start', .12, { steps: words.steps, action: words.source, run: () => open('https://github.com/lkjsxc/akebono', '_blank', 'noopener') });
  door('list', .5, { devices: known.map(host => {
    const row = document.createElement('li'), go = document.createElement('button'), forget = document.createElement('button');
    go.className = 'go';
    go.append(twice(host) ? `${label(host)} (${host.id.slice(0, 4)})` : label(host), Object.assign(document.createElement('small'), { textContent: `${words.last} ${new Date(host.seen).toLocaleString()}` }));
    go.onclick = () => { attempt = 0; connect(host.id); };
    forget.className = 'forget';
    forget.textContent = words.forget;
    forget.onclick = async () => { await hosts.remove(host.id); list(); };
    row.append(go, forget);
    return row;
  }) });
}

function connect(host, secret) {
  stop();
  current = host;
  history.replaceState(null, '', `${location.pathname}${location.search}#${host}`);
  const cancel = { action: words.cancel, quiet: true, run: () => link.close('left') };
  if ($('stage').hidden && !attempt) door('connecting', .3, cancel);
  const mine = link = new Link(host, secret, { relayOnly: query.get('path') === 'relay', hold: query.get('hold') ?? undefined });
  const on = (type, run) => mine.addEventListener(type, event => { if (link === mine) run(event.detail); });
  on('wait', () => door('wait', .55, cancel));
  on('paired', room => { if (room) remember(host, { room }); });
  on('live', () => {
    attempt = 0;
    remember(host, {});
    $('door').hidden = true;
    $('stage').hidden = false;
    // Not again when a connection comes back by itself: that empties the picture, and a still screen sends no other.
    if (!mine.watched) {
      mine.watched = true;
      video.srcObject = mine.stream;
      video.play().catch(() => {});
      unstick(mine);
      watch(mine);
    }
    if (matchMedia('(pointer: fine)').matches) keys.focus({ preventScroll: true });
    notice();
  });
  on('state', next => { state = next; $('stage').classList.toggle('watch', !!next.watch); if (next.name) remember(host, { name: String(next.name).slice(0, 40), relays: Array.isArray(next.relays) ? next.relays.map(String) : [] }); if (!mine.lost) notice(); });
  on('flow', told => speed.hear(told, performance.now()));
  on('second', v => { speed.second(v, v.trip, video.requestVideoFrameCallback && !away ? painted : undefined, performance.now()); painted = 0; away = document.hidden; });
  on('lost', () => notice(words.lost));
  on('closed', reason => {
    if (reason === 'left') return list();
    if (reason === 'lost' || reason === 'offline') {
      if (reason === 'lost') notice(words.lost);
      if (reason === 'offline') door('offline', .05, { action: words.all, run: list });
      // Unreachable is not used up: a link opened a little early must still pair. After a connection it has done its work.
      retry = setTimeout(() => connect(host, reason === 'offline' ? secret : undefined), Math.min(15000, 500 * 2 ** attempt++));
      return;
    }
    // Networks lose the first packets now and then; only what fails three times needs a person.
    if (reason === 'failed' && attempt < 2) { attempt++; door('connecting', .3, cancel); retry = setTimeout(() => connect(host, secret), 500); return; }
    if (reason in words) door(reason, .05, { action: reason === 'failed' ? words.again : words.all, run: reason === 'failed' ? () => connect(host, secret) : list });
  });
}

function watch(mine) {
  if (link !== mine || mine.done) return;
  video.requestVideoFrameCallback?.((_, frame) => { painted++; mine.presented = frame.presentedFrames; mine.shown(frame.rtpTimestamp); watch(mine); });
}

// WebKit on Linux never starts a video attached before its first frame, though it decodes it. Attached again, it starts. Attaching late everywhere
// instead would lose the first frame in Chromium, and a still screen has no second one.
async function unstick(mine) {
  while (link === mine && !mine.done && !video.videoWidth) {
    await new Promise(resolve => setTimeout(resolve, 700));
    if (link === mine && !video.videoWidth && await mine.decoded()) { video.srcObject = new MediaStream(mine.stream.getTracks()); video.play().catch(() => {}); }
  }
}

let remembering = Promise.resolve();
function remember(id, more) {
  return remembering = remembering.then(async () => {
    const before = (await hosts.all()).find(host => host.id === id);
    await hosts.put({ ...before, id, ...more, seen: Date.now() });
  }).catch(() => {});
}

// Any page can link here, and whoever types into a screen should know whose it is.
async function meet(host, secret) {
  speed = flow();
  if ((await hosts.all()).some(known => known.id === host)) return connect(host, secret);
  stop();
  door('meet', .3, { action: words.connect, run: () => connect(host, secret) });
}

function notice(message) {
  const say = message ?? (!state.k ? '' : !state.sharing ? (state.watch ? words.watchAsleep : words.asleep) : state.watch ? words.watchOnly : !state.control ? words.viewOnly : state.own ? words.own : '');
  $('notice').textContent = say;
  $('notice').hidden = !say;
  video.style.opacity = state.k && !state.sharing ? 0 : 1;
  if (say === words.viewOnly || say === words.watchOnly) setTimeout(() => { if ($('notice').textContent === say) $('notice').hidden = true; }, 6000);
}

// Pointer -------------------------------------------------------------------

function place(event) {
  const box = video.getBoundingClientRect();
  const w = video.videoWidth || state.w || 1, h = video.videoHeight || state.h || 1;
  const scale = Math.min(box.width / w, box.height / h);
  return { x: (event.clientX - box.left - (box.width - w * scale) / 2) / (w * scale), y: (event.clientY - box.top - (box.height - h * scale) / 2) / (h * scale) };
}
// The buttons stand beside the picture, wherever it ends.
video.addEventListener('resize', () => $('stage').style.setProperty('--shape', video.videoWidth / video.videoHeight));
const round = p => ({ x: +p.x.toFixed(4), y: +p.y.toFixed(4) });
const inside = p => p.x >= 0 && p.x <= 1 && p.y >= 0 && p.y <= 1;
const held = new Map();
let finger = 0;

glass.addEventListener('pointerdown', event => {
  event.preventDefault();
  if (state.watch) return;
  if (event.pointerType === 'mouse' && event.button === 2) return link.send({ k: 'go', to: 'back' });
  if (event.pointerType === 'mouse' && event.button !== 0) return;
  if (event.pointerType === 'mouse') keys.focus({ preventScroll: true });
  const p = place(event);
  if (!inside(p)) return;
  glass.setPointerCapture(event.pointerId);
  const id = finger++ % 1000;
  held.set(event.pointerId, id);
  link.send({ k: 'd', i: id, ...round(p) });
});
glass.addEventListener('pointermove', event => {
  const id = held.get(event.pointerId);
  if (id !== undefined) link.send({ k: 'm', i: id, ...round(place(event)) });
});
for (const type of ['pointerup', 'pointercancel']) glass.addEventListener(type, event => {
  const id = held.get(event.pointerId);
  if (id === undefined) return;
  held.delete(event.pointerId);
  link.send({ k: 'u', i: id, ...round(place(event)) });
});
glass.addEventListener('contextmenu', event => event.preventDefault());

// The wheel is a finger that follows it and lifts when it rests.
let wheel;
glass.addEventListener('wheel', event => {
  event.preventDefault();
  if (state.watch) return;
  const unit = event.deltaMode === 1 ? 24 : 1, box = video.getBoundingClientRect();
  if (!wheel) {
    const p = place(event);
    if (!inside(p)) return;
    wheel = { id: finger++ % 1000, ...p };
    link.send({ k: 'd', i: wheel.id, ...round(p) });
  }
  wheel.x -= event.deltaX * unit / box.width;
  wheel.y -= event.deltaY * unit / box.height;
  link.send({ k: 'm', i: wheel.id, ...round(wheel) });
  const lift = () => { link.send({ k: 'u', i: wheel.id, ...round(wheel) }); wheel = null; };
  clearTimeout(wheel.rest);
  if (wheel.y < .03 || wheel.y > .97 || wheel.x < .03 || wheel.x > .97) lift(); else wheel.rest = setTimeout(lift, 90);
}, { passive: false });

// Keyboard ------------------------------------------------------------------

const special = { Enter: 66, Backspace: 67, Tab: 61, ArrowUp: 19, ArrowDown: 20, ArrowLeft: 21, ArrowRight: 22, Delete: 112, Home: 122, End: 123, PageUp: 92, PageDown: 93 };
keys.addEventListener('keydown', event => {
  // Safari sends the Enter that accepts composed text after the composition has ended, marked only by this code.
  if (state.watch || event.isComposing || event.keyCode === 229) return;
  const command = event.ctrlKey || event.metaKey;
  let code = special[event.key];
  // Paste is left to the browser: it brings this device's clipboard as text.
  if (!code && command && /^[acxz]$/i.test(event.key)) code = 29 + event.key.toLowerCase().charCodeAt(0) - 97;
  if (event.key === 'Escape') link.send({ k: 'go', to: 'back' });
  else if (code) link.send({ k: 'key', c: code, meta: (event.shiftKey ? 0x41 : 0) | (command ? 0x3000 : 0) | (event.altKey ? 0x12 : 0) });
  else return;
  event.preventDefault();
});
const typed = () => { if (keys.value) link.send({ k: 'text', s: keys.value }); keys.value = ''; };
keys.addEventListener('input', event => { if (!event.isComposing) typed(); });
keys.addEventListener('compositionend', typed);

// Dock ----------------------------------------------------------------------

function sound(on) {
  video.muted = !on;
  $('dock').querySelector('[data-do=sound]').setAttribute('aria-pressed', on);
}
sound(false);
// Browsers allow sound only after a gesture; the first one turns it on.
addEventListener('pointerup', event => { if (!event.target.closest('[data-do=sound]')) sound(true); }, { once: true });

$('dock').addEventListener('click', event => {
  const what = event.target.closest('button')?.dataset.do;
  if (['back', 'home', 'recents'].includes(what)) link.send({ k: 'go', to: what });
  if (what === 'keyboard') document.activeElement === keys && !matchMedia('(pointer: fine)').matches ? keys.blur() : keys.focus({ preventScroll: true });
  if (what === 'sound') sound(video.muted);
  if (what === 'hide') tuck(true);
  if (what === 'full') document.fullscreenElement ? document.exitFullscreen() : $('stage').requestFullscreen?.();
  if (what === 'speed') { $('speed').hidden = !$('speed').hidden; localStorage.speed = $('speed').hidden ? '' : 1; gauge(); }
  if (what === 'leave') link.close('left');
});
for (const id of ['dock', 'show']) $(id).addEventListener('pointerdown', event => event.preventDefault()); // Keep the keyboard open.

// The buttons can be put away, here and for the next time. A strip stays beside the picture, never on it, and brings them back.
function tuck(gone) {
  const from = gone ? $('dock') : $('show'), focused = from.contains(document.activeElement);
  $('stage').classList.toggle('tucked', gone);
  $('show').hidden = !gone;
  if (globalThis.localStorage) localStorage.tucked = gone ? 1 : '';
  if (focused) (gone ? $('show') : $('dock').querySelector('[data-do=hide]')).focus();
}
$('show').title = words.show;
$('show').setAttribute('aria-label', words.show);
$('show').onclick = () => tuck(false);
if (globalThis.localStorage?.tucked) tuck(true);

// In full screen the picture has the whole display. The buttons come when the pointer nears their edge, and a resting pointer goes.
let resting;
function stir(event) {
  if (!document.fullscreenElement) return;
  const { right, bottom } = $('stage').getBoundingClientRect(), wide = matchMedia('(min-aspect-ratio: 1/1)').matches;
  $('stage').classList.toggle('near', !event || (wide ? right - event.clientX : bottom - event.clientY) < 110);
  $('stage').classList.remove('resting');
  clearTimeout(resting);
  resting = setTimeout(() => { $('stage').classList.remove('near'); $('stage').classList.add('resting'); }, 2500);
}
for (const type of ['pointermove', 'pointerdown']) addEventListener(type, stir);
document.addEventListener('fullscreenchange', () => { clearTimeout(resting); $('stage').classList.remove('near', 'resting'); stir(); });
addEventListener('blur', () => { held.clear(); link?.live && link.send({ k: 'x' }); });

setInterval(async () => {
  if (!link?.live || document.hidden) return;
  const path = await link.path();
  // From capture to picture where the browser can tell. The round trip alone is a small part of what a person feels.
  const late = link.late();
  if (path) $('delay').textContent = `${late === undefined ? `${words.trip}\n${Math.round(path.rtt)}` : `${words.late}\n${late}`} ms\n${path.relayed ? words.relay : words.direct}`;
}, 2000);

// Which side is slow ----------------------------------------------------------

function gauge() {
  $('dock').querySelector('[data-do=speed]').setAttribute('aria-pressed', !$('speed').hidden);
  if ($('speed').hidden || $('stage').hidden) return;
  const now = speed.view(performance.now()), { slow, gap } = now;
  const side = { device: 'device', network: 'network', narrow: 'network', bunched: 'network', silent: 'network', here: 'here' }[slow];
  $('verdict').textContent = words.slow[slow ?? 'wait'];
  $('why').textContent = words.why[slow] ?? '';
  const whole = n => Number.isFinite(n) ? Math.round(n) : '–', ms = (name, n) => Number.isFinite(n) ? `${name} ${n < 10 ? n.toFixed(1) : Math.round(n)} ms` : '';
  const row = (side, name, count, time = '') => [side, name, whole(count), time];
  $('flow').replaceChildren(...[
    row('device', words.step.screen, now.screen),
    row('device', words.step.sent, now.sent, ms(words.step.each, now.encodeMs)),
    row('network', words.step.came, now.came, Number.isFinite(now.trip) ? `${words.trip} ${Math.round(now.trip)} ms` : ''),
    row('here', words.step.decoded, now.decoded, ms(words.step.each, now.decodeMs)),
    row('here', words.step.shown, now.shown),
  ].map(([where, ...cells], i, all) => {
    const line = document.createElement('tr');
    line.className = where === side || (slow === 'bunched' && i === 4) ? 'slow' : ''; // The number that shows it stands in the last line.
    for (const text of [all[i - 1]?.[0] === where ? '' : words.side[where], ...cells]) line.append(Object.assign(document.createElement('td'), { textContent: text }));
    return line;
  }));
  $('gap').hidden = !gap;
  if (gap) $('gap').textContent = words.gap(new Date(gap.at).toLocaleTimeString(), gap.seconds, gap.known ? gap.busy : undefined);
}
$('speed').hidden = !globalThis.localStorage?.speed;
gauge();
setInterval(() => { speed.awake(performance.now()); gauge(); }, 1000);
$('per').textContent = words.step.per;

if (query.has('measure')) import('./measure.js').then(m => { window.measure = (n, gap) => m.measure(link, video, n, gap); window.hear = () => m.hear(link); window.link = () => link; });

// Tells the device at once that this page has gone.
addEventListener('pagehide', () => link?.close('left'));

function route() {
  const [host, secret] = location.hash.slice(1).split('.');
  attempt = 0;
  if (/^[a-z2-7]{26}$/.test(host)) meet(host, secret); else list();
}
addEventListener('hashchange', route);
route();
