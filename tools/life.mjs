// What happens to a session when things around it change: life.mjs URL PROFILE OUT [ONLY]
// Same needs as try.mjs, and AKEBONO_RESTART, a shell command that restarts the server. It leaves the browser paired.
import { adb, check, finish, live, measuring, page, run, sleep, url, visit } from './lib.mjs';
const sh = command => run('bash', ['-c', command], 45000);
const notice = () => page.evaluate(() => document.querySelector('#notice').hidden ? '' : document.querySelector('#notice').textContent);
const title = () => page.evaluate(() => document.querySelector('#door').hidden ? '' : document.querySelector('#title').textContent);
// The video element's own count stays at zero for a live stream in Firefox.
const frames = () => page.evaluate(() => link().decoded());
const move = async () => { const before = await frames(); adb('shell', 'cmd', 'statusbar', 'expand-notifications'); await sleep(900); adb('shell', 'cmd', 'statusbar', 'collapse'); await sleep(900); return await frames() - before; };
const until = async (test, ms) => { const end = Date.now() + ms; while (Date.now() < end) { if (await test()) return true; await sleep(150); } return false; };

const pair = async (before = () => {}) => {
  const link = sh('tools/press --link').trim();
  adb('shell', 'am', 'start', '-n', 'com.lkjsxc.akebono/.MainActivity');
  await visit(measuring(link));
  await until(async () => /Waiting for approval/.test(await title()), 8000);
  const asked = await title();
  await before();
  sh('tools/press Allow');
  adb('shell', 'input', 'keyevent', 'HOME');
  await live(10000);
  return [/Waiting for approval/.test(asked), { asked }];
};

await visit(url);
if (await until(async () => /Pairing removed/.test(await title()), 2500)) await check('picture', () => pair());
await check('picture', async () => { await live(); await sleep(800); return [await move() > 3]; });

await check('server restart leaves the picture alone', async () => {
  sh(process.env.AKEBONO_RESTART);
  const shown = await notice(), moved = await move();
  return [!shown && moved > 3 && !await title(), { moved }];
});

await check('the network goes and comes back', async () => {
  adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'enable');
  const said = await until(async () => await notice() || await title(), 15000), words = await notice() || await title();
  adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'disable');
  const from = Date.now();
  await live(35000);
  const back = Date.now() - from;
  // Firefox can revive its old connection, and then the picture stands still for up to two seconds more.
  const moving = await until(async () => await move() > 3, 6000);
  return [said && moving, { words, backMs: back, movingMs: Date.now() - from }];
});

await check('locking stops sharing and says so; sharing again brings the picture back', async () => {
  adb('shell', 'input', 'keyevent', 'SLEEP');
  const said = await until(notice, 6000), words = await notice();
  adb('shell', 'input', 'keyevent', 'WAKEUP'); adb('shell', 'wm', 'dismiss-keyguard');
  await sleep(600);
  sh('. tools/share.sh');
  await live(8000);
  const each = [await move(), await move(), await move()], moved = each[1];
  return [said && moved > 3, { words, each }];
});

await check('a viewer cannot press anything in akebono itself', async () => {
  adb('shell', 'am', 'start', '-n', 'com.lkjsxc.akebono/.MainActivity'); await sleep(1500);
  const [x, y] = sh("tools/press --where 'Pair browser'").trim().split(' ').map(Number);
  await page.evaluate(([x, y]) => { link().send({ k: 'd', i: 1, x, y }); setTimeout(() => link().send({ k: 'u', i: 1, x, y }), 60); }, [x, y]);
  await sleep(1200);
  let opened = true;
  try { sh('tools/press Close'); } catch { opened = false; }
  const words = await notice();
  adb('shell', 'input', 'keyevent', 'HOME'); await sleep(1000);
  return [!opened && x > 0 && y < 1 && words && !await notice(), { x, y, words }];
});

await check('typing ends with the viewer that typed', async () => {
  const typed = () => adb('logcat', '-d', '-s', 'try:I', '-v', 'raw').split('\n').filter(l => l.includes('"k":"text"')).length;
  adb('shell', 'am', 'start', '--activity-clear-task', '-n', 'com.lkjsxc.akebono/.TryActivity'); await sleep(1500);
  await page.evaluate(() => { link().send({ k: 'd', i: 2, x: .5, y: .07 }); link().send({ k: 'u', i: 2, x: .5, y: .07 }); });
  await sleep(1000);
  adb('logcat', '-c');
  await page.evaluate(() => { for (let i = 0; i < 6000; i++) { link().send({ k: 'text', s: 'a' }); link().send({ k: 'key', c: 67, meta: 0 }); } });
  await sleep(700);
  sh('tools/press --revoke');
  await sleep(500);
  const before = typed(); await sleep(1500);
  const after = typed();
  return [before > 0 && after === before, { before, after }];
});
await check('pairing after that', () => pair());

await check('removing a viewer that resists ends its session at once and keeps it out', async () => {
  // Every new channel once made the host store this viewer again.
  await page.evaluate(() => { const { pc } = link(); setInterval(() => { try { for (let i = 0; i < 5; i++) { const c = pc.createDataChannel('act'); setTimeout(() => c.close(), 300); } } catch {} }, 4); });
  await sleep(500);
  adb('shell', 'am', 'start', '-n', 'com.lkjsxc.akebono/.MainActivity'); await sleep(700);
  sh('tools/press Remove'); await sleep(500);
  sh('tools/press Remove'); // The question it asks.
  const from = Date.now();
  const out = await until(async () => /Pairing removed/.test(await title()), 8000);
  return [out, { ms: Date.now() - from, title: await title() }];
});

await check('pairing again', () => pair());
await check('a used link is only an address', async () => { await page.reload(); await live(10000); return [true]; });
await check('a page closed before it could note the pairing still gets back in', async () => {
  sh('tools/press --revoke');
  await until(async () => /Pairing removed/.test(await title()), 8000);
  await pair(() => page.evaluate(() => { const put = IDBObjectStore.prototype.put; IDBObjectStore.prototype.put = function (value, ...key) { return this.name === 'hosts' ? this.count() : put.call(this, value, ...key); }; }));
  await visit(url); await live(10000); return [true];
});
await finish();
