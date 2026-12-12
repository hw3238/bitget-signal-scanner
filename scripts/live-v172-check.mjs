/**
 * 🐋 라이브(배포본) v1.7.2 확인 — https://hw3238.github.io/bitget-signal-scanner/
 *
 *   node scripts/live-v172-check.mjs
 *
 *  1) 배포본 version.json = 1.7.2 (versionCode 25) · 최신 릴리즈 = v1.7.2 · APK 자산 이름 유지
 *  2) 412×915: 메뉴 → 급등 탐색기 진입 → 433종 안팎 전 종목 스캔 → 카드 렌더
 *  3) 🐋 수상한 거래: 배지·근거·차트/보너스 분리 표시 · 6종 필터(🐋 포함) · 대형 메이저 0건
 *  4) 콘솔/페이지 오류 0건(네트워크 429·자원 로드 제외) · 412px 오버플로 0건
 *  5) 스크린샷: docs/screens/257-live-v172-surge.png · 258-live-v172-whale-filter.png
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
check('배포본 version.json = 1.7.2 / versionCode 25', meta.versionName === '1.7.2' && meta.versionCode === 25, `${meta.versionName} (${meta.versionCode})`);
check('배포본 notes 에 🐋 수상한 거래가 들어간다', /수상한 거래/.test(meta.notes) && /메이저/.test(meta.notes), meta.notes.slice(0, 80));

const release = await (
  await fetch('https://api.github.com/repos/hw3238/bitget-signal-scanner/releases/latest', {
    headers: { 'user-agent': 'cota-live-check' },
  })
).json();
check(
  '최신 릴리즈 = v1.7.2 · APK 자산 이름 유지',
  release?.tag_name === 'v1.7.2' && (release?.assets ?? []).some((a) => a.name === 'bitget-crt-scanner.apk'),
  `${release?.tag_name} · ${(release?.assets ?? []).map((a) => a.name).join(',')}`,
);

const browser = await chromium.launch({ args: ['--no-sandbox', '--disable-dev-shm-usage'] });
const ctx = await browser.newContext({
  viewport: { width: 412, height: 915 },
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
  localStorage.setItem('cota.profile.v1', JSON.stringify({ style: 'conservative', updatedAt: Date.now() }));
  if (!localStorage.getItem('bgss.settings.v1')) localStorage.setItem('bgss.settings.v1', JSON.stringify({ refreshSec: 0 }));
});

const page = await ctx.newPage();
const errors = [];
page.on('console', (m) => {
  if (m.type() === 'error') errors.push(m.text());
});
page.on('pageerror', (e) => errors.push(String(e)));

await page.goto(URL, { waitUntil: 'domcontentloaded' });
await page.waitForFunction(
  () => {
    const b = document.querySelector('.scanner-tab .rescan');
    return !!b && !b.classList.contains('busy');
  },
  { timeout: 180000 },
);
await page.locator('.bottom-nav button[data-tab="menu"]').click();
await page.waitForTimeout(700);
const hub = await page.evaluate(() => ({
  title: document.querySelector('.menu-row[data-menu="surge"] .menu-copy b')?.textContent?.replace(/\s+/g, ' ').trim(),
  desc: document.querySelector('.menu-row[data-menu="surge"] .menu-copy span')?.textContent?.replace(/\s+/g, ' ').trim(),
}));
check('라이브 메뉴: 급등 탐색기 설명에 🐋 수상한 거래', /수상한 거래/.test(hub.desc ?? '') && /급등 탐색기/.test(hub.title ?? ''), `${hub.title} · ${hub.desc}`);

await page.locator('.menu-row[data-menu="surge"]').click();
await page.waitForSelector('.surge-card', { timeout: 240000 });
await page.waitForFunction(() => !document.querySelector('[data-surge-progress]'), { timeout: 240000 });
await page.waitForTimeout(500);

const view = await page.evaluate(() => ({
  sub: document.querySelector('[data-surge-sub]')?.textContent?.replace(/\s+/g, ' ').trim(),
  kpis: [...document.querySelectorAll('.surge-kpi')].map((k) => `${k.querySelector('span')?.textContent}=${k.querySelector('b')?.textContent}`),
  filters: [...document.querySelectorAll('.surge-filters button')].map((b) => b.dataset.filter),
  cards: [...document.querySelectorAll('.surge-card')].map((c) => ({
    base: c.querySelector('.surge-name b')?.firstChild?.textContent?.trim(),
    score: Number(c.dataset.score),
    split: c.querySelector('[data-score-split]')?.textContent?.replace(/\s+/g, ' ').trim(),
    badge: !!c.querySelector('[data-whale-badge]'),
    whaleOn: !!c.querySelector('[data-whale-block]')?.classList.contains('on'),
    sigs: [...(c.querySelector('[data-whale-block]')?.querySelectorAll('li') ?? [])].map((li) => li.querySelector('.surge-whale-line b')?.textContent?.trim()),
  })),
  overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
}));
check('라이브: 알트 전 종목 스캔 문구', /알트 \d+종 전 종목/.test(view.sub ?? '') && /대형 메이저/.test(view.sub ?? ''), view.sub);
check('라이브: 카드 12장 렌더', view.cards.length === 12, `${view.cards.length}장 · TOP ${view.cards[0]?.base} ${view.cards[0]?.score}점`);
check('라이브: 차트 + 🐋 점수 분리 표시', view.cards.every((c) => /^차트 \d+( \+ 🐋 \d+)?$/.test(c.split ?? '')), view.cards[0]?.split);
check('라이브: 🐋 배지 = 수상한 거래 블록', view.cards.every((c) => c.badge === c.whaleOn), `배지 ${view.cards.filter((c) => c.badge).length}장`);
check('라이브: 필터 6종(🐋 포함)', view.filters.join(',') === 'all,sweep,divergence,absorption,short,suspicious', view.filters.join(','));
check('라이브: 412px 오버플로 0건', !view.overflow);
await page.screenshot({ path: `${OUT}/257-live-v172-surge.png` });

await page.locator('.surge-filters button[data-filter="suspicious"]').click();
await page.waitForTimeout(500);
const flagged = await page.evaluate(() => [...document.querySelectorAll('.surge-card')].map((c) => c.dataset.symbol));
check(
  '라이브: 🐋 필터 = 포착 종목만',
  flagged.length > 0 &&
    (await page.evaluate(
      () => [...document.querySelectorAll('.surge-card')].every((c) => c.querySelector('[data-whale-block]')?.classList.contains('on')),
    )),
  flagged.slice(0, 6).join(','),
);
await page.screenshot({ path: `${OUT}/258-live-v172-whale-filter.png` });

const realErrors = errors.filter((e) => !/429|Failed to load resource/.test(e));
check('라이브: 콘솔·페이지 오류 0건(네트워크 제외)', realErrors.length === 0, JSON.stringify(realErrors.slice(0, 3)));

await browser.close();
const ok = checks.every((c) => c.ok);
console.log(`\n${ok ? '✅' : '❌'} 라이브 v1.7.2 확인 ${ok ? '통과' : '실패'} (${checks.length}개 확인)`);
if (!ok) process.exitCode = 1;
