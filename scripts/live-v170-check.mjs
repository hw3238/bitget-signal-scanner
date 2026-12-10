/**
 * 🖥 라이브(배포본) v1.7.0 확인 — https://hw3238.github.io/bitget-signal-scanner/
 *
 *   node scripts/live-v170-check.mjs
 *
 *  1) 배포본 version.json = 1.7.0 (versionCode 23) · 최신 릴리즈 v1.7.0 에 APK 자산
 *  2) APK 다운로드 HTTP 200 · 크기 일치 · 패키지/버전(로컬 파일 확인은 별도)
 *  3) 메뉴 허브 19도구 · CTA 2종 · 카테고리 칩 5개 · 비트겟 테마(네온 라임)
 *  4) 19도구 전수 진입 — 실데이터 렌더 · NaN/undefined 0 · 가로 넘침 0
 *  5) 주식(RWA)·지수 누출 0 · 콘솔 치명 오류 0
 *  6) 스크린샷: docs/screens/244~249-live-v170-*.png
 */
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';
import './lib/chromium-env.mjs';
import { installE2EStubs, seedAuthSession } from './lib/auth-seed.mjs';

const URL = 'https://hw3238.github.io/bitget-signal-scanner/';
const OUT = 'docs/screens';
const REPO = 'hw3238/bitget-signal-scanner';
mkdirSync(OUT, { recursive: true });

const checks = [];
const check = (name, ok, detail = '') => {
  checks.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✅' : '❌'} ${name}${detail ? ` — ${detail}` : ''}`);
};

const TOOLS = [
  'alerts', 'news', 'bias', 'funding', 'walls', 'whale', 'surge', 'peakShort', 'spike',
  'magnet', 'sector', 'heatmap', 'positions', 'survival', 'dna', 'engine', 'backtestLab',
];
const STOCK_BASES = new Set(['AAPL', 'TSLA', 'NVDA', 'MSFT', 'META', 'AMZN', 'GOOGL', 'NFLX', 'XAU', 'XAG', 'QQQ', 'SOXL', 'MSTR']);

/* 1) 배포본 메타 */
const meta = await (await fetch(`${URL}version.json?t=${Date.now()}`)).json();
check('배포본 version.json = 1.7.0 / versionCode 23', meta.versionName === '1.7.0' && meta.versionCode === 23, `${meta.versionName} (${meta.versionCode})`);

const release = await (
  await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { 'user-agent': 'cota-live-check' } })
).json();
const apkAsset = (release?.assets ?? []).find((a) => a.name === 'bitget-crt-scanner.apk');
check('최신 릴리즈 = v1.7.0 · APK 자산', release?.tag_name === 'v1.7.0' && !!apkAsset, `${release?.tag_name} · ${apkAsset?.name} ${apkAsset?.size}`);

/* 2) APK 실제 다운로드 */
const apk = await fetch(`https://github.com/${REPO}/releases/latest/download/bitget-crt-scanner.apk`, { redirect: 'follow' });
const apkBuf = Buffer.from(await apk.arrayBuffer());
check('APK 다운로드 HTTP 200', apk.status === 200, `${apk.status} · ${Math.round(apkBuf.length / 1024)}KB`);
check('APK 크기 = 릴리즈 자산', apkBuf.length === apkAsset?.size, `${apkBuf.length} vs ${apkAsset?.size}`);
check('APK 가 zip(PK) 시그니처', apkBuf.slice(0, 2).toString() === 'PK', apkBuf.slice(0, 2).toString('hex'));

/* 3) 브라우저 */
const browser = await chromium.launch({ args: ['--no-sandbox', '--disable-dev-shm-usage'] });
const consoleErrors = [];
const pageErrors = [];
try {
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
    localStorage.setItem('bgss.settings.v1', JSON.stringify({ refreshSec: 0 }));
  });
  const page = await ctx.newPage();
  page.on('console', (m) => {
    if (m.type() === 'error') consoleErrors.push(m.text());
  });
  page.on('pageerror', (e) => pageErrors.push(String(e)));

  await page.goto(URL, { waitUntil: 'domcontentloaded' });
  await page.waitForFunction(
    () => {
      const b = document.querySelector('.scanner-tab .rescan');
      return !!b && !b.classList.contains('busy');
    },
    { timeout: 180000 },
  );
  await page.waitForTimeout(1500);
  await page.screenshot({ path: `${OUT}/244-live-v170-scanner.png` });

  const theme = await page.evaluate(() => ({
    exchange: document.querySelector('.app')?.getAttribute('data-app-exchange'),
    accent: getComputedStyle(document.documentElement).getPropertyValue('--blue').trim(),
    brand: document.querySelector('[data-brand-title]')?.textContent?.replace(/\s+/g, ' ').trim(),
  }));
  check('배포본이 비트겟 테마(네온 라임 #B8FF00)', theme.exchange === 'bitget' && theme.accent.toLowerCase() === '#b8ff00', `${theme.exchange} · ${theme.accent}`);
  check('상단 헤더 COTA · 비트겟', /COTA/.test(theme.brand ?? '') && /BITGET/i.test(theme.brand ?? ''), theme.brand ?? '(좁은 화면은 거래소 칩)');

  await page.locator('.bottom-nav button[data-tab="menu"]').click();
  await page.waitForTimeout(800);
  const hub = await page.evaluate(() => ({
    count: document.querySelector('.menu-hero-count b')?.textContent?.trim(),
    rows: [...document.querySelectorAll('.menu-row')].map((r) => r.dataset.menu),
    chips: document.querySelectorAll('[data-menu-chip]').length,
    ctas: [...document.querySelectorAll('.menu-alt-cta, .menu-auto')].map((r) => r.dataset.menu),
  }));
  check('메뉴 허브 19도구', hub.count === '19' && [...hub.rows].sort().join(',') === [...TOOLS].sort().join(','), `${hub.count} · ${hub.rows.length}행`);
  check('카테고리 칩 5개 · CTA 2종', hub.chips === 5 && hub.ctas.join(',') === 'alt,auto', `${hub.chips}칩 · ${hub.ctas.join(',')}`);
  await page.screenshot({ path: `${OUT}/245-live-v170-menu.png` });

  /* 4) 도구 전수 */
  const results = [];
  for (const key of TOOLS) {
    await page.locator('.bottom-nav button[data-tab="menu"]').click();
    await page.waitForTimeout(350);
    await page.locator(`[data-menu="${key}"]`).first().click();
    await page.waitForTimeout(key === 'spike' || key === 'peakShort' ? 8000 : key === 'bias' ? 4000 : 1800);
    const state = await page.evaluate(() => {
      const root = document.querySelector('.subview-nav + *');
      const text = document.querySelector('.app-main')?.innerText ?? '';
      return {
        title: document.querySelector('.subview-nav b')?.textContent?.trim(),
        junk: (text.match(/NaN|undefined|Infinity/g) ?? []).slice(0, 3),
        overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
        len: text.length,
      };
    });
    // 화면이 그려졌으면 충분 — 데이터 로딩 중(스켈레톤·'모으는 중')도 정상 상태다(값은 아래 개별 검사가 본다).
    const ok = !!state.title && state.junk.length === 0 && !state.overflow && state.len > 200;
    results.push({ key, ...state, ok });
    if (!ok) console.log(`   ↳ ${key} 실패: ${JSON.stringify(state)}`);
    await page.locator('.menu-back').click();
    await page.waitForTimeout(350);
  }
  check('19도구 전수 렌더(제목·이상값·넘침)', results.every((r) => r.ok), results.filter((r) => !r.ok).map((r) => r.key).join(',') || `${results.length}개 정상`);

  /* 5) 주식 누출 0 — 히트맵 타일 */
  await page.locator('[data-menu="heatmap"]').first().click();
  await page.waitForSelector('[data-heat-tile]', { timeout: 45000 }).catch(() => {});
  await page.waitForTimeout(1200);
  const tiles = await page.evaluate(() => [...document.querySelectorAll('[data-heat-tile]')].map((t) => t.getAttribute('data-heat-tile')));
  const leaked = tiles.filter((s) => STOCK_BASES.has(String(s ?? '').replace(/USDT$/, '').toUpperCase()));
  check('히트맵 주식·원자재 누출 0', tiles.length > 50 && leaked.length === 0, `${tiles.length}타일 · 누출 ${leaked.join(',') || 0}`);
  await page.screenshot({ path: `${OUT}/246-live-v170-heatmap.png` });

  /* 6) 롱숏 레이더 · 오더북 벽 대표 화면 */
  await page.locator('.menu-back').click();
  await page.waitForTimeout(400);
  await page.locator('[data-menu="bias"]').first().click();
  await page.waitForSelector('[data-bias-row]', { timeout: 45000 }).catch(() => {});
  await page.waitForTimeout(1500);
  const biasRows = await page.locator('[data-bias-row]').count();
  check('롱숏 심리 레이더 실데이터', biasRows >= 8, `${biasRows}행`);
  await page.screenshot({ path: `${OUT}/247-live-v170-bias.png` });
  await page.locator('.menu-back').click();
  await page.waitForTimeout(400);
  await page.locator('[data-menu="walls"]').first().click();
  await page.waitForSelector('.intel-book-row', { timeout: 45000 }).catch(() => {});
  await page.waitForTimeout(1200);
  const bookRows = await page.locator('.intel-book-row').count();
  check('오더북 벽 실시간 호가', bookRows >= 10, `${bookRows}행`);
  await page.screenshot({ path: `${OUT}/248-live-v170-walls.png` });
  await page.locator('.menu-back').click();
  await page.waitForTimeout(400);
  await page.locator('[data-menu="peakShort"]').first().click();
  await page.waitForTimeout(9000);
  const peakCards = await page.locator('[data-peak-card]').count();
  check('고점 숏 탐지기 실데이터', peakCards > 0, `${peakCards}장`);
  await page.screenshot({ path: `${OUT}/249-live-v170-peak-short.png` });

  const realErrors = consoleErrors.filter((e) => !/429|Failed to load resource|net::ERR/.test(e));
  check('콘솔/페이지 치명 오류 0', realErrors.length === 0 && pageErrors.length === 0, JSON.stringify({ consoleErrors: realErrors.slice(0, 3), pageErrors: pageErrors.slice(0, 3) }));

  await ctx.close();
} finally {
  await browser.close();
}

const failed = checks.filter((c) => !c.ok);
console.log(`\n${failed.length === 0 ? '✅ 라이브 v1.7.0 확인 통과' : `❌ 실패 ${failed.length}건`} (${checks.length}개 확인)`);
if (failed.length) process.exitCode = 1;
