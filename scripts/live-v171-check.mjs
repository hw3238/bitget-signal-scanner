/**
 * 🛡 라이브(배포본) v1.7.1 확인 — https://hw3238.github.io/bitget-signal-scanner/
 *
 *   node scripts/live-v171-check.mjs
 *
 *  1) 배포본 version.json = 1.7.1 (versionCode 24) · 릴리즈 노트에 통합계정(UTA) 본절 SL 수정이 실려 있다
 *  2) 최신 릴리즈 = v1.7.1 · APK 자산 크기 일치 · 다운로드 HTTP 200 · zip(PK) 시그니처
 *  3) 배포 번들(JS)에 v1.7.1 문자열이 들어 있다(설정 화면 버전 안내의 근거)
 *  4) 실브라우저 390×844: 설정 화면에 v1.7.1 표기 · 콘솔 치명 오류 0
 *  5) 스크린샷: docs/screens/250-live-v171-settings.png
 *
 *   실행: node scripts/live-v171-check.mjs
 */
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';
import './lib/chromium-env.mjs';
import { installE2EStubs, seedAuthSession } from './lib/auth-seed.mjs';

const SITE = 'https://hw3238.github.io/bitget-signal-scanner/';
const OUT = 'docs/screens';
const REPO = 'hw3238/bitget-signal-scanner';
const VERSION = '1.7.1';
const VERSION_CODE = 24;
mkdirSync(OUT, { recursive: true });

const checks = [];
const check = (name, ok, detail = '') => {
  checks.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✅' : '❌'} ${name}${detail ? ` — ${detail}` : ''}`);
};

/* 1) 배포본 메타 */
const meta = await (await fetch(`${SITE}version.json?t=${Date.now()}`)).json();
check(
  `배포본 version.json = ${VERSION} / versionCode ${VERSION_CODE}`,
  meta.versionName === VERSION && meta.versionCode === VERSION_CODE,
  `${meta.versionName} (${meta.versionCode})`,
);
check('릴리즈 노트에 통합계정(UTA) 본절 SL 수정', /UTA|통합계정/.test(meta.notes ?? '') && /본절/.test(meta.notes ?? ''), (meta.notes ?? '').slice(0, 60));

/* 2) 릴리즈 · APK */
const release = await (
  await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { 'user-agent': 'cota-live-check' } })
).json();
const apkAsset = (release?.assets ?? []).find((a) => a.name === 'bitget-crt-scanner.apk');
check(
  `최신 릴리즈 = v${VERSION} · APK 자산`,
  release?.tag_name === `v${VERSION}` && !!apkAsset,
  `${release?.tag_name} · ${apkAsset?.name} ${apkAsset?.size}`,
);
const apk = await fetch(`https://github.com/${REPO}/releases/latest/download/bitget-crt-scanner.apk`, { redirect: 'follow' });
const apkBuf = Buffer.from(await apk.arrayBuffer());
check('APK 다운로드 HTTP 200', apk.status === 200, `${apk.status} · ${Math.round(apkBuf.length / 1024)}KB`);
check('APK 크기 = 릴리즈 자산', apkBuf.length === apkAsset?.size, `${apkBuf.length} vs ${apkAsset?.size}`);
check('APK 가 zip(PK) 시그니처', apkBuf.slice(0, 2).toString() === 'PK', apkBuf.slice(0, 2).toString('hex'));

/* 3) 배포 번들에 버전 문자열 */
const html = await (await fetch(`${SITE}?t=${Date.now()}`)).text();
const jsPath = (html.match(/src="([^"]*assets\/index-[^"]+\.js)"/) ?? [])[1] ?? '';
const bundle = jsPath ? await (await fetch(new URL(jsPath, SITE))).text() : '';
check('배포 번들에 v1.7.1 표기', bundle.includes(VERSION), jsPath || '(번들 경로를 찾지 못함)');

/* 4) 실브라우저 — 설정 화면 버전 안내 */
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

  await page.goto(SITE, { waitUntil: 'domcontentloaded' });
  await page.waitForFunction(
    () => {
      const b = document.querySelector('.scanner-tab .rescan');
      return !!b && !b.classList.contains('busy');
    },
    { timeout: 150000 },
  );
  await page.waitForTimeout(1200);
  await page.locator('.bottom-nav button[data-tab="settings"]').click();
  await page.waitForTimeout(1200);
  const settingsText = await page.evaluate(
    () => document.querySelector('.settings-tab, [data-settings]')?.innerText ?? document.body.innerText.slice(0, 6000),
  );
  check(`설정 화면 버전 안내 v${VERSION}`, new RegExp(`v?${VERSION.replace(/\./g, '\\.')}`).test(settingsText), (settingsText.match(/1\.7\.\d/g) ?? []).join(','));

  const fatal = consoleErrors.filter((e) => !/429|Failed to load resource|net::ERR/.test(e));
  check('콘솔/페이지 치명 오류 0건', fatal.length === 0 && pageErrors.length === 0, JSON.stringify([...fatal.slice(0, 3), ...pageErrors.slice(0, 3)]));
  await page.screenshot({ path: `${OUT}/250-live-v171-settings.png` });
  await ctx.close();
} finally {
  await browser.close();
}

const failed = checks.filter((c) => !c.ok);
console.log(`\n${failed.length ? `❌ 실패 ${failed.length}건` : '✅ 라이브 v1.7.1 확인 통과'} (${checks.length}개 확인)`);
if (failed.length) process.exit(1);
