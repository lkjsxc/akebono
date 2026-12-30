// Everything a paired viewer does, checked on the device: try.mjs URL PROFILE OUT [ONLY]
// ONLY is a pattern: checks whose name does not match are left out.
// Needs a debug build that is on, sharing and allowed to control, and adb on the path. Exits 1 if a check fails.
import { engine } from './browser.mjs';
import { adb, check, context, finish, live, out, page, sleep, url, visit } from './lib.mjs';
const log = () => adb('logcat', '-d', '-s', 'try:I', '-v', 'raw').split('\n').filter(l => l.startsWith('{')).map(l => JSON.parse(l));
const fresh = () => adb('logcat', '-c');
const text = () => log().filter(e => e.k === 'text').at(-1)?.s;
const at = (x, y) => page.evaluate(([x, y]) => {
  const v = document.querySelector('#screen'), b = v.getBoundingClientRect(), s = Math.min(b.width / v.videoWidth, b.height / v.videoHeight);
  return [b.left + b.width / 2 + (x - .5) * v.videoWidth * s, b.top + b.height / 2 + (y - .5) * v.videoHeight * s];
}, [x, y]);
const [W, H] = adb('shell', 'wm', 'size').match(/(\d+)x(\d+)/).slice(1).map(Number);

const turn = way => { adb('shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0'); adb('shell', 'settings', 'put', 'system', 'user_rotation', String(way)); };

// Chromium takes fingers and composed text from outside the page. The others get the events a browser would send, made in the page: that
// checks our handling of them, not the browser's own.
const cdp = engine === 'chromium' && await context.newCDPSession(page);
let down = [];
async function touch(type, points) {
  if (cdp) return cdp.send('Input.dispatchTouchEvent', { type, touchPoints: points });
  await page.evaluate(([type, points, down]) => {
    const glass = document.querySelector('#glass');
    glass.setPointerCapture = () => {}; // Refused for a pointer that does not exist.
    const tell = (name, p) => glass.dispatchEvent(new PointerEvent(name, { pointerId: 100 + p.id, pointerType: 'touch', clientX: p.x, clientY: p.y, bubbles: true, cancelable: true }));
    if (type !== 'touchEnd') for (const p of points) tell(type === 'touchStart' ? 'pointerdown' : 'pointermove', p);
    else for (const p of down) if (!points.some(q => q.id === p.id)) tell('pointerup', p);
  }, [type, points, down]);
  down = points;
}
async function compose(draft, text) {
  if (cdp) {
    await cdp.send('Input.imeSetComposition', { text: draft, selectionStart: draft.length, selectionEnd: draft.length });
    return cdp.send('Input.insertText', { text });
  }
  await page.evaluate(([draft, text, engine]) => {
    const keys = document.querySelector('#keys'), tell = (type, name, isComposing, data) => keys.dispatchEvent(new type(name, { bubbles: true, isComposing, data }));
    tell(CompositionEvent, 'compositionstart', false, '');
    for (const s of [draft, text]) { keys.value = s; tell(CompositionEvent, 'compositionupdate', false, s); tell(InputEvent, 'input', true, s); }
    tell(CompositionEvent, 'compositionend', false, text);
    // The key that accepted the text comes last in Safari, marked only by its code. Firefox sends one more input event.
    if (engine === 'webkit') keys.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 229, bubbles: true, cancelable: true }));
    else tell(InputEvent, 'input', false, text);
  }, [draft, text, engine]);
}

turn(0);
fresh();
adb('shell', 'am', 'start', '--activity-clear-task', '-n', 'com.lkjsxc.akebono/.TryActivity'); // Each one left open would add its own tone.
await visit(url);

await check('picture', async () => { await live(); await sleep(1500); return [true, await page.textContent('#delay')]; });

await check('tap lands within 1% of where it was aimed', async () => {
  fresh();
  await page.mouse.click(...await at(.25, .6));
  await sleep(700);
  const events = log().filter(e => e.k === 'touch'), first = events[0]?.p[0];
  return [events[0]?.a === 'ACTION_DOWN' && events.at(-1)?.a === 'ACTION_UP' && Math.abs(first[0] / W - .25) < .01 && Math.abs(first[1] / H - .6) < .01, { at: first, of: [W, H], events: events.length }];
});

await check('drag follows and is one touch', async () => {
  fresh();
  await page.mouse.move(...await at(.2, .5));
  await page.mouse.down();
  for (let i = 1; i <= 40; i++) { await page.mouse.move(...await at(.2 + .6 * i / 40, .5 + .2 * i / 40)); await sleep(12); }
  await page.mouse.up();
  await sleep(700);
  const events = log().filter(e => e.k === 'touch'), last = events.at(-1), downs = events.filter(e => e.a === 'ACTION_DOWN').length;
  return [downs === 1 && last.a === 'ACTION_UP' && Math.abs(last.p[0][0] / W - .8) < .01 && Math.abs(last.p[0][1] / H - .7) < .01 && events.length > 15,
    { downs, moves: events.length - 2, samples: events.reduce((n, e) => n + (e.n ?? 1), 0), ms: last?.t, end: last?.p[0] }];
});

await check('long press is held', async () => {
  fresh();
  await page.mouse.move(...await at(.5, .6));
  await page.mouse.down(); await sleep(900); await page.mouse.up(); await sleep(500);
  const events = log().filter(e => e.k === 'touch'), last = events.at(-1);
  return [events.filter(e => e.a === 'ACTION_DOWN').length === 1 && last.a === 'ACTION_UP' && last.t > 750, { ms: last?.t }];
});

await check('two fingers pinch', async () => {
  fresh();
  const points = async d => [await at(.5 - d, .6), await at(.5 + d, .6)].map(([x, y], i) => ({ x, y, id: i + 1 }));
  await touch('touchStart', await points(.1));
  for (let i = 1; i <= 20; i++) { await touch('touchMove', await points(.1 + .25 * i / 20)); await sleep(16); }
  await touch('touchEnd', (await points(.35)).slice(0, 1));
  await sleep(150);
  await touch('touchEnd', []);
  await sleep(700);
  const events = log().filter(e => e.k === 'touch'), two = events.filter(e => e.p.length === 2), last = two.at(-1);
  return [two.length > 5 && Math.abs(Math.abs(last.p[0][0] - last.p[1][0]) / W - .7) < .03 && events.at(-1).a === 'ACTION_UP', { two: two.length, last: last?.p, kinds: [...new Set(events.map(e => e.a))] }];
});

await check('wheel scrolls', async () => {
  fresh();
  await page.mouse.move(...await at(.5, .6));
  for (let i = 0; i < 5; i++) { await page.mouse.wheel(0, 40); await sleep(20); }
  await sleep(700);
  const events = log().filter(e => e.k === 'touch');
  return [events.length > 2 && events.at(-1).a === 'ACTION_UP' && events.at(-1).p[0][1] < events[0].p[0][1], { from: events[0]?.p[0], to: events.at(-1)?.p[0] }];
});

await check('typing', async () => {
  await page.mouse.click(...await at(.5, .07));
  await sleep(800);
  await page.keyboard.type('Hello, 42', { delay: 30 });
  await sleep(600);
  return [text() === 'Hello, 42', text()];
});
await check('Japanese text through composition', async () => {
  await compose('あけ', '曙');
  await sleep(600);
  return [text() === 'Hello, 42曙', text()];
});
await check('Backspace, arrows and select all', async () => {
  await page.keyboard.press('Backspace');
  await page.keyboard.press('ArrowLeft');
  await page.keyboard.type('x');
  await sleep(500);
  const middle = text();
  await page.keyboard.press('Control+a');
  await page.keyboard.type('z');
  await sleep(500);
  return [middle === 'Hello, 4x2' && text() === 'z', [middle, text()]];
});

await check('Shift with Left, Home and End selects', async () => {
  const seen = [];
  for (const [before, keys] of [[[], ['ArrowLeft', 'ArrowLeft']], [[], ['Home']], [['Home'], ['End']]]) {
    await page.keyboard.press('Control+a'); await page.keyboard.type('abcd');
    for (const key of before) await page.keyboard.press(key);
    for (const key of keys) await page.keyboard.press(`Shift+${key}`);
    await page.keyboard.type('z');
    await sleep(700);
    seen.push(text());
  }
  return [seen.join() === 'abz,z,z', seen];
});

await check('a paste of 5000 characters arrives whole', async () => {
  const pasted = Array.from({ length: 1000 }, (_, i) => String(i).padStart(4, '0') + (i % 50 === 49 ? '\n' : ' ')).join('');
  const hash = [...pasted].reduce((h, c) => (Math.imul(h, 31) + c.charCodeAt(0)) | 0, 0);
  await page.evaluate(s => { const from = document.createElement('textarea'); from.id = 'from'; from.value = s; document.body.append(from); from.select(); }, pasted);
  await page.keyboard.press('Control+c');
  await page.evaluate(() => { document.querySelector('#from').remove(); document.querySelector('#keys').focus(); });
  await page.keyboard.press('Control+a'); await page.keyboard.press('Control+v');
  await sleep(2000);
  const last = log().filter(e => e.k === 'text').at(-1);
  return [last?.n === 5000 && last.hash === hash, { n: last?.n, same: last?.hash === hash }];
});

await check('a burst of typing keeps its order', async () => {
  await page.keyboard.press('Control+a'); await page.keyboard.press('Backspace');
  await sleep(500);
  const letters = 'the quick brown fox jumps over it';
  await page.evaluate(s => { for (const c of s) { link().send({ k: 'text', s: c }); if (c === ' ') link().send({ k: 'key', c: 67, meta: 0 }); } }, letters);
  await sleep(1500);
  return [text() === letters.replaceAll(' ', ''), text()];
});

await check('sound is the 1 kHz tone', async () => { const heard = await page.evaluate(() => window.hear()); return [Math.abs(heard.hz - 1000) < 12 && heard.db > -50, heard]; });

const shape = () => page.evaluate(() => { const v = document.querySelector('#screen'); return [v.videoWidth, v.videoHeight]; });
await check('the device keyboard is out of the way', async () => {
  const shown = adb('shell', 'dumpsys input_method | grep mInputShown').match(/mInputShown=(\w+)/)?.[1];
  return [shown === 'false', { shown }];
});

await check('turning the device turns the picture', async () => {
  turn(1);
  await page.waitForFunction(() => { const v = document.querySelector('#screen'); return v.videoWidth > v.videoHeight; }, null, { timeout: 8000 });
  await sleep(800);
  fresh();
  await page.mouse.click(...await at(.25, .7));
  await sleep(700);
  const first = log().find(e => e.k === 'touch')?.p[0], wide = await shape();
  await page.screenshot({ path: `${out}-turned.png` });
  return [first && Math.abs(first[0] / H - .25) < .01 && Math.abs(first[1] / W - .7) < .01, { wide, at: first }];
});
turn(0);
await sleep(2000);

await check('the buttons go and leave nothing, also after a reload; a tap still lands; mouse, F2 and fingers bring them back, also in full screen', async () => {
  const seen = () => page.evaluate(() => { const s = getComputedStyle(document.querySelector('#dock')); return +(s.opacity > .9 && s.pointerEvents !== 'none'); });
  const wide = () => page.evaluate(() => { const g = document.querySelector('#glass').getBoundingClientRect(); return Math.round(g.left + g.right - innerWidth); });
  const { width, height } = page.viewportSize(), ways = {}, gone = async () => { await page.mouse.move(width / 2, height / 2); await sleep(400); return 1 - await seen(); };
  await page.click('[data-do=hide]');
  await page.mouse.move(width - 40, height / 2); await sleep(400);
  const quiet = 1 - await seen(); // The pointer that hid them does not bring them back at once.
  await visit(url); await live(); await sleep(1500);
  const middle = await wide(), away = await gone();
  fresh();
  await page.mouse.click(...await at(.25, .6)); await sleep(700);
  const first = log().find(e => e.k === 'touch')?.p[0];
  await page.waitForFunction(() => document.querySelector('#hint').hidden, null, { timeout: 8000 });
  await page.screenshot({ path: `${out}-hidden.png` });
  const fingers = async places => { await touch('touchStart', places.map(([x, y], id) => ({ x, y, id }))); await touch('touchEnd', []); await sleep(400); };
  const all = async (where, touches) => {
    await page.mouse.move(width - 5, height / 2, { steps: 3 }); await sleep(400);
    ways[`${where} mouse`] = [await seen(), await gone()];
    await page.keyboard.press('F2'); await sleep(400);
    const on = await seen(); if (where === 'window') await sleep(5200); // Longer than they stay without the focus.
    const stays = await seen(); await page.keyboard.press('F2'); await sleep(400);
    ways[`${where} F2`] = [on, stays, 1 - await seen()];
    for (const [name, places] of touches) { await fingers(places); ways[`${where} ${name}`] = [await seen(), await gone()]; }
  };
  const three = ['three fingers', [await at(.3, .4), await at(.5, .4), await at(.7, .4)]];
  await all('window', [['beside', [[20, height / 2]]], three]);
  await fingers([await at(.5, .4)]);
  const one = 1 - await seen();
  if (engine === 'chromium') {
    await page.evaluate(() => document.querySelector('#stage').requestFullscreen()); await sleep(3500);
    await all('full', [three]);
    await page.evaluate(() => document.exitFullscreen()); await sleep(800);
  }
  await page.mouse.move(width - 5, height / 2, { steps: 3 }); await sleep(400);
  await page.click('[data-do=hide]'); await gone();
  const back = await seen();
  return [quiet && away && one && back && Math.abs(middle) < 3 && Object.values(ways).flat().every(Boolean) && first && Math.abs(first[0] / W - .25) < .01 && Math.abs(first[1] / H - .6) < .01, { quiet, away, middle, one, back, ways, at: first }];
});

await check('Home and Back', async () => {
  const front = () => adb('shell', 'dumpsys', 'activity', 'activities').match(/topResumedActivity=ActivityRecord\{(\d+) \S+ (\S+)/)?.slice(1) ?? [];
  await page.click('[data-do=home]'); await sleep(1500);
  const home = front();
  adb('shell', 'am', 'start', '-n', 'com.lkjsxc.akebono/.TryActivity'); await sleep(1500);
  const opened = front();
  await page.click('[data-do=back]'); await sleep(1500);
  return [!home[1].includes('akebono') && opened[1].includes('TryActivity') && front()[0] !== opened[0], { home, opened, after: front() }];
});

await finish();
