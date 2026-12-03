/**
 * 🤖 라이브(배포본) v1.6.4 확인 — https://hw3238.github.io/bitget-signal-scanner/
 *
 *   node scripts/live-v164-check.mjs
 *
 *  1) 배포본 version.json = 1.6.4 (versionCode 19) · 최신 릴리즈 = v1.6.4 · APK 자산 이름 유지
 *  2) 스캐너: 자산 필터(코인·주식선물·전체) · 카드 렌더 · 콘솔 오류 0
 *  3) 메뉴 → 자동매매: 허용 종목 4택(전체 코인·코인+주식·주식선물만·메이저 4종) · 50% 반익절 본절 안내
 *  4) 스크린샷: docs/screens/232-live-v164-scanner.png · 233-live-v164-auto-scope.png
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
check('배포본 version.json = 1.6.4 / versionCode 19', meta.versionName === '1.6.4' && meta.versionCode === 19, `${meta.versionName} (${meta.versionCode})`);
check('배포본 notes 에 감시 노출·본절 SL 이 들어간다', /감시 시그널 무조건 노출/.test(meta.notes) && /본절 스탑로스/.test(meta.notes), meta.notes);

const release = await (
  await fetch('https://api.github.com/repos/hw3238/bitget-signal-scanner/releases/latest', {
    headers: { 'user-agent': 'cota-live-check' },
  })
).json();
check(
  '최신 릴리즈 = v1.6.4 · APK 자산 이름 유지',
  release?.tag_name === 'v1.6.4' && (release?.assets ?? []).some((a) => a.name === 'bitget-crt-scanner.apk'),
  `${release?.tag_name} · ${(release?.assets ?? []).map((a) => a.name).join(',')}`,
);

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
const errors = [];
page.on('console', (m) => {
  if (m.type() === 'error' && !/Failed to load resource|ERR_FAILED|403/.test(m.text())) errors.push(m.text());
});
page.on('pageerror', (e) => errors.push(String(e)));

await page.goto(URL, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('.scanner-tab', { timeout: 60000 });
await page.waitForFunction(
  () => {
    const b = document.querySelector('.scanner-tab .rescan');
    return !!b && !b.classList.contains('busy');
  },
  { timeout: 180000 },
);
await page.waitForTimeout(1200);

const text = (sel) => page.evaluate((s) => document.querySelector(s)?.textContent?.replace(/\s+/g, ' ').trim() ?? '', sel);
const count = (sel) => page.evaluate((s) => document.querySelectorAll(s).length, sel);

check((await count('[data-asset-filter] button[data-asset="stock"]')) === 1, '스캐너 자산 필터에 주식선물 유지');
const cards = await count('.signal-card:not(.skeleton)');
check(cards > 0, '시그널 카드 렌더', `${cards}건`);
check(/손익비 1\.5R 이상/.test(await text('.list-head')), '필터 요약 문구', (await text('.list-head')).slice(0, 80));
await page.screenshot({ path: `${OUT}/232-live-v164-scanner.png`, fullPage: false });

/* ---------- 메뉴 → 자동매매: 허용 종목 4택 ---------- */
await page.evaluate(() => document.querySelector('[data-tab="menu"]')?.click());
await page.waitForTimeout(500);
await page.locator('[data-menu="auto"]').click();
await page.waitForTimeout(800);
const scopes = await page.evaluate(() =>
  [...document.querySelectorAll('[data-auto-symbols]')].map((b) => ({
    key: b.getAttribute('data-auto-symbols'),
    label: b.textContent.trim(),
    on: b.classList.contains('on'),
  })),
);
check(
  '허용 종목 4택(전체 코인·코인+주식·주식선물만·메이저 4종)',
  scopes.map((s) => s.key).join(',') === 'crypto,all,stocks,majors',
  scopes.map((s) => s.label).join(' · '),
);
check('기본 허용 종목 = 전체 코인', scopes.some((s) => s.key === 'crypto' && s.on));
const autoText = await text('.auto-options');
check(/코인\+주식/.test(autoText) && /주식선물만/.test(autoText), '주식선물 허용 선택지 표시');
const guards = await text('[data-auto-guards]');
check(/본절가로 이동/.test(guards), '50% 반익절 문구에 본절 SL 안내', (guards.match(/50%[^·]{0,90}/) ?? [''])[0]);
await page.locator('.auto-options').screenshot({ path: `${OUT}/233-live-v164-auto-scope.png` }).catch(() => {});
await page.screenshot({ path: `${OUT}/234-live-v164-autotrade.png`, fullPage: true }).catch(() => {});

check('콘솔 오류 0건', errors.length === 0, errors.slice(0, 2).join(' | '));

console.log('');
console.log(`라이브 v1.6.4 확인: ${checks.filter((c) => c.ok).length}/${checks.length} 통과`);
await browser.close();
if (checks.some((c) => !c.ok)) process.exit(1);
