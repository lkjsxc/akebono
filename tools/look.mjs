// Screenshots of the viewer for judging by eye: look.mjs URL PROFILE OUT. A paired phone-sized Japanese viewer, upright and on its side, then its list.
import { createRequire } from 'node:module';
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT ?? 'playwright');
const [url, profile, out] = process.argv.slice(2);
const context = await chromium.launchPersistentContext(profile, { executablePath: process.env.CHROMIUM, viewport: { width: 393, height: 780 }, deviceScaleFactor: 2, hasTouch: true, isMobile: true, locale: 'ja-JP' });
const page = context.pages()[0] ?? await context.newPage();
await page.goto(url);
await page.waitForFunction(() => document.querySelector('#screen').videoWidth > 0 && !document.querySelector('#stage').hidden, null, { timeout: 15000 }).catch(() => {});
await page.waitForTimeout(2500);
await page.screenshot({ path: `${out}-tall.png` });
await page.setViewportSize({ width: 780, height: 360 });
await page.waitForTimeout(500);
await page.screenshot({ path: `${out}-wide.png` });
await page.setViewportSize({ width: 393, height: 780 });
await page.locator('[data-do=leave]').click({ timeout: 3000 }).catch(() => {});
await page.waitForTimeout(1300);
await page.screenshot({ path: `${out}-list.png` });
process.exit(0);
