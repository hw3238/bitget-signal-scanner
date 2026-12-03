/**
 * 📈 라이브(배포본) v1.6.3 확인 — https://hw3238.github.io/bitget-signal-scanner/
 *
 *   node scripts/live-v163-check.mjs
 *
 *  1) 배포본 version.json = 1.6.3 (versionCode 18)
 *  2) 스캐너: 자산 필터에 `주식선물` 복원 · 주식 카드 렌더 · 카드 손익비 1.2R 이상
 *  3) 시황: `주식 선물 시황` 보드 렌더
 *  4) 메뉴 → 전략엔진: `주식 선물 전용 매매법` 패널(4기법·백테스트 수치)
 *  스크린샷: docs/screens/221-live-v163-scanner-stock.png · 222-live-v163-stock-cards.png
 *            223-live-v163-market-stock.png · 224-live-v163-engine-stock.png (390×844)
 */
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';
import './lib/chromium-env.mjs';
import { installE2EStubs, seedAuthSession } from './lib/auth-seed.mjs';

const URL = 'https://hw3238.github.io/bitget-signal-scanner/';
const OUT = 'docs/screens';
mkdirSync(OUT, { recursive: true });

const checks = [];
const check = (name, ok, detail = '') => {
  checks.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✅' : '❌'} ${name}${detail ? ` — ${detail}` : ''}`);
};

const meta = await (await fetch(`${URL}version.json?t=${Date.now()}`)).json();
check('배포본 version.json = 1.6.3 / versionCode 18', meta.versionName === '1.6.3' && meta.versionCode === 18, `${meta.versionName} (${meta.versionCode})`);

const browser = await chromium.launch({ args: ['--no-sandbox', '--disable-dev-shm-usage'] });
const ctx = await browser.newContext({
  viewport: { width: 390, height: 844 },
  deviceScaleFactor: 2,
  isMobile: true,
  hasTouch: true,
  locale: 'ko-KR',
  timezoneId: 'Asia/Seoul',
});
await ctx.addInitScript(seedAuthSession);
await installE2EStubs(ctx);
await ctx.addInitScript(() => {
  localStorage.setItem('cota.exchange.v1', 'bitget');
  if (!localStorage.getItem('bgss.settings.v1')) localStorage.setItem('bgss.settings.v1', JSON.stringify({ refreshSec: 0 }));
});

const page = await ctx.newPage();
const consoleErrors = [];
page.on('console', (m) => {
  if (m.type() === 'error') consoleErrors.push(m.text());
});
page.on('pageerror', (e) => consoleErrors.push(String(e)));

await page.goto(URL, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('[data-exchange-chip]', { timeout: 60000 });
const started = Date.now();
await page.waitForFunction(
  () => {
    const b = document.querySelector('.scanner-tab .rescan');
    return !!b && !b.classList.contains('busy');
  },
  { timeout: 180000 },
);
const scanSec = ((Date.now() - started) / 1000).toFixed(1);
const cards0 = await page.locator('.scanner-tab .signal-card:not(.skeleton)').count();
check('첫 스캔 완료', cards0 > 0, `${cards0}건 · ${scanSec}초`);

const assets = await page.evaluate(() =>
  [...document.querySelectorAll('.scanner-tab [data-asset-filter] button')].map((b) => (b.textContent ?? '').trim()),
);
check('자산 필터 = 코인·주식선물·전체', assets.includes('코인') && assets.includes('주식선물') && assets.includes('전체'), assets.join(','));

await page.locator('.scanner-tab [data-asset-filter] button[data-asset="stock"]').first().click();
await page.waitForTimeout(1200);
const stockCards = await page.locator('.scanner-tab .signal-card:not(.skeleton)').count();
check('주식선물 필터 → 카드 렌더', stockCards > 0, `${stockCards}건`);
if (stockCards === 0) {
  const toggle = page.locator('.scanner-tab .ghost-toggle').first();
  if (((await toggle.textContent()) ?? '').includes('진행중만')) {
    await toggle.click();
    await page.waitForTimeout(900);
  }
}
const stockInfo = await page.evaluate(() => {
  const cards = [...document.querySelectorAll('.scanner-tab .signal-card:not(.skeleton)')];
  return cards.map((c) => ({
    text: (c.textContent ?? '').replace(/\s+/g, ' ').trim(),
    badge: (c.querySelector('.asset')?.textContent ?? '').trim(),
    rr: ((c.textContent ?? '').match(/손익비\s*1\s*:\s*([\d.]+)/) ?? [])[1] ?? '',
    strategy: (c.querySelector('.sym-sub')?.textContent ?? '').trim(),
    note: (c.querySelector('[data-stock-signal-note]')?.textContent ?? '').trim(),
  }));
});
const shownCards = stockInfo.length;
check('주식선물 카드 배지 = 주식선물', shownCards > 0 && stockInfo.every((c) => c.badge === '주식선물'), `${shownCards}건 · ${[...new Set(stockInfo.map((c) => c.badge))].join(',')}`);
const rrs = stockInfo.map((c) => Number(c.rr)).filter((n) => Number.isFinite(n));
check('주식선물 카드 손익비 ≥ 1.2R', rrs.length > 0 && rrs.every((r) => r >= 1.2 - 1e-9), rrs.map((r) => `${r}R`).join(' · '));
check(
  '주식선물 카드 = 4기법 중 하나',
  stockInfo.every((c) => /주식 눌림·반등|주식 ST·돈치안|주식 레인지 돌파|주식 RSI2 회귀/.test(c.strategy)),
  [...new Set(stockInfo.map((c) => c.strategy))].slice(0, 4).join(' | '),
);
check('주식 카드에 자동매매·푸시 제외 안내', stockInfo.every((c) => /시그널 전용/.test(c.note)), stockInfo[0]?.note ?? '');
await page.screenshot({ path: `${OUT}/221-live-v163-scanner-stock.png` });
await page.locator('.scanner-tab .card-grid').screenshot({ path: `${OUT}/222-live-v163-stock-cards.png` }).catch(async () => {
  await page.screenshot({ path: `${OUT}/222-live-v163-stock-cards.png` });
});

/* 시황 → 주식 선물 보드 */
await page.evaluate(() => document.querySelector('[data-tab="market"]')?.click());
await page.waitForSelector('[data-stock-board]', { timeout: 60000 });
await page.waitForTimeout(800);
const board = await page.evaluate(() => {
  const el = document.querySelector('[data-stock-board]');
  return {
    text: (el?.textContent ?? '').replace(/\s+/g, ' ').trim(),
    rows: el?.querySelectorAll('li').length ?? 0,
    signals: el?.querySelectorAll('.stock-signal-badge').length ?? 0,
  };
});
check('시황: 주식 선물 보드 렌더', board.rows > 0, `${board.rows}행 · 시그널 배지 ${board.signals}건`);
check('시황: 주식 보드 안내 문구', /주식 선물/.test(board.text) && /승률 우선/.test(board.text), board.text.slice(0, 90));
await page.locator('[data-stock-board]').screenshot({ path: `${OUT}/223-live-v163-market-stock.png` }).catch(async () => {
  await page.locator('[data-stock-board]').scrollIntoViewIfNeeded();
  await page.waitForTimeout(400);
  await page.screenshot({ path: `${OUT}/223-live-v163-market-stock.png` });
});

/* 메뉴 → 전략엔진 */
await page.evaluate(() => document.querySelector('[data-tab="menu"]')?.click());
await page.waitForTimeout(500);
await page.locator('[data-menu="engine"]').click();
await page.waitForSelector('[data-stock-engine]', { timeout: 30000 });
await page.waitForTimeout(700);
const engine = await page.evaluate(() => {
  const el = document.querySelector('[data-stock-engine]');
  return { text: (el?.textContent ?? '').replace(/\s+/g, ' ').trim(), rows: el?.querySelectorAll('.strat-row').length ?? 0 };
});
check('전략엔진: 주식 선물 전용 매매법 4기법', engine.rows === 4, `${engine.rows}기법`);
check(
  '전략엔진: 주식 백테스트 수치 표기(승률·기대값·PF)',
  /주식 백테스트/.test(engine.text) && /승률/.test(engine.text) && /기대값/.test(engine.text),
  engine.text.slice(0, 120),
);
await page.locator('[data-stock-engine]').screenshot({ path: `${OUT}/224-live-v163-engine-stock.png` }).catch(async () => {
  await page.locator('[data-stock-engine]').scrollIntoViewIfNeeded();
  await page.waitForTimeout(400);
  await page.screenshot({ path: `${OUT}/224-live-v163-engine-stock.png` });
});

check('콘솔 에러 0건', consoleErrors.length === 0, consoleErrors.slice(0, 2).join(' | '));

await browser.close();

const pass = checks.filter((c) => c.ok).length;
console.log(`\n라이브 v1.6.3 확인: ${pass}/${checks.length} 통과`);
if (pass !== checks.length) process.exit(1);
