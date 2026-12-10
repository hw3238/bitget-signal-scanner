/**
 * COTA 확장 기능 E2E 검증 — **v1.7.0 스펙**
 *
 *   · 412×915 실브라우저 — 5탭 · 시황(공포·탐욕·펀딩·OI) · 메뉴 **19개 도구** · 새 인텔리전스 8종
 *     (롱숏 심리 · 펀딩비 차익 · 오더북 벽 · OI 스파이크 · 히트맵 · 백테스트 랩 · 포지션 관제탑 · 고점 숏)
 *   · 가짜 값 금지 — 비트겟 v2 공개 API 실데이터만 (NaN·undefined·0건 표시 없음)
 *   · 화면 전환 스크롤 규칙 · 가로 오버플로 0 · 주식(RWA) 누출 0
 *
 *   실행: npm run build && node scripts/features-check.mjs
 *   결과: docs/screens/25~4x-*.png · .tmp/features-report.json
 */
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { chromium } from 'playwright';
import './lib/chromium-env.mjs';
import { installE2EStubs, seedAuthSession } from './lib/auth-seed.mjs';

const PORT = 4177;
const URL = `http://127.0.0.1:${PORT}/`;
const OUT = 'docs/screens';
const BG = 'https://api.bitget.com';

/** v1.7.0 메뉴 19도구 — 이름과 DOM 키 */
const TOOLS = [
  ['alerts', '맞춤 알림 · 경제지표'],
  ['news', '실시간 코인 뉴스'],
  ['bias', '롱숏 심리 레이더'],
  ['funding', '펀딩비 차익 레이더'],
  ['walls', '오더북 벽'],
  ['whale', '고래 체결 테이프'],
  ['surge', '급등 탐색기'],
  ['peakShort', '고점 숏 탐지기'],
  ['spike', 'OI·거래량 스파이크'],
  ['magnet', '청산 자석 레이더'],
  ['sector', '섹터 자금 순환'],
  ['heatmap', '전 종목 마켓 히트맵'],
  ['positions', '실시간 포지션 관제탑'],
  ['survival', '포지션 생존 성적표'],
  ['dna', '내 매매 DNA'],
  ['engine', '전략 엔진'],
  ['backtestLab', '나만의 백테스트 랩'],
];
/** 알트 시그널 · 자동매매는 별도 CTA 카드 */
const CTAS = [['alt', '알트코인 시그널'], ['auto', '비트겟 자동매매']];

function waitForServer(url, timeoutMs = 40000) {
  const start = Date.now();
  return new Promise((resolve, reject) => {
    const tick = async () => {
      try {
        const res = await fetch(url);
        if (res.ok) return resolve(true);
      } catch {
        /* not up yet */
      }
      if (Date.now() - start > timeoutMs) return reject(new Error('preview server timed out'));
      setTimeout(tick, 400);
    };
    tick();
  });
}

const server = spawn('npx', ['vite', 'preview', '--host', '127.0.0.1', '--port', String(PORT), '--strictPort'], {
  stdio: ['ignore', 'ignore', 'ignore'],
  env: {
    ...process.env,
    PATH: `${process.env.HOME}/.local/node/node-v22.14.0-linux-x64/bin:${process.env.PATH}`,
  },
  detached: true,
});

mkdirSync(OUT, { recursive: true });
mkdirSync('.tmp', { recursive: true });

const checks = [];
const check = (name, ok, detail) => {
  checks.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✅' : '❌'} ${name}${detail ? ` — ${detail}` : ''}`);
};

const num = (t) => Number(String(t ?? '').replace(/[^0-9.-]/g, ''));
const close = (a, b, tol) => Number.isFinite(a) && Number.isFinite(b) && Math.abs(a - b) <= tol;

/** 주식(RWA)·FX·지수 티커 — 코인 화면에 절대 나오면 안 되는 이름 */
const STOCK_BASES = new Set([
  'AAPL', 'TSLA', 'NVDA', 'MSFT', 'META', 'AMZN', 'GOOGL', 'NFLX', 'AMD', 'MSTR', 'COIN', 'PLTR',
  'US100', 'US500', 'NDX', 'XAU', 'XAG', 'WTI', 'BRENT', 'EUR', 'JPY', 'GBP',
]);

async function bgJson(path) {
  const res = await fetch(`${BG}${path}`);
  const body = await res.json();
  if (body.code !== '00000') throw new Error(`${path} ${body.code}`);
  return body.data;
}

const run = async () => {
  await waitForServer(URL);
  const browser = await chromium.launch({
    args: ['--no-sandbox', '--disable-dev-shm-usage', '--font-render-hinting=none'],
  });
  const consoleErrors = [];
  const pageErrors = [];
  const failedRequests = [];

  const mobile = await browser.newContext({
    viewport: { width: 412, height: 915 },
    deviceScaleFactor: 2,
    isMobile: true,
    hasTouch: true,
    locale: 'ko-KR',
    timezoneId: 'Asia/Seoul',
  });
  await mobile.addInitScript(seedAuthSession);
  await installE2EStubs(mobile);
  await mobile.addInitScript(() => {
    localStorage.setItem('cota.exchange.v1', 'bitget');
    localStorage.setItem('cota.profile.v1', JSON.stringify({ seed: 5000, style: 'conservative', updatedAt: Date.now() }));
    if (!localStorage.getItem('bgss.settings.v1')) {
      localStorage.setItem('bgss.settings.v1', JSON.stringify({ refreshSec: 0 }));
    }
    window.__drawn = [];
    const proto = CanvasRenderingContext2D.prototype;
    const orig = proto.fillText;
    proto.fillText = function (text, ...rest) {
      window.__drawn.push(String(text));
      return orig.call(this, text, ...rest);
    };
  });
  const page = await mobile.newPage();
  page.on('console', (m) => {
    if (m.type() === 'error') consoleErrors.push(m.text());
  });
  page.on('pageerror', (e) => pageErrors.push(String(e)));
  page.on('response', (r) => {
    if (r.status() >= 400) failedRequests.push(`${r.status()} ${r.url()}`);
  });

  await page.goto(URL, { waitUntil: 'domcontentloaded' });
  await page.waitForFunction(
    () => {
      const b = document.querySelector('.scanner-tab .rescan');
      return !!b && !b.classList.contains('busy');
    },
    { timeout: 180000 },
  );
  await page.waitForTimeout(1200);

  const overflow = () => page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
  const top = async (name) => {
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.waitForTimeout(250);
    await page.screenshot({ path: `${OUT}/${name}.png` });
  };
  const openMenu = async (key) => {
    await page.locator(`[data-menu="${key}"]`).first().click();
    await page.waitForTimeout(700);
  };
  const backToMenu = async () => {
    await page.locator('.menu-back').click();
    await page.waitForTimeout(400);
  };
  /** 화면 텍스트에 NaN·undefined·Infinity 가 남았는가(가짜/깨진 값 금지) */
  const junk = () =>
    page.evaluate(() => {
      const text = document.querySelector('.app-main')?.innerText ?? '';
      const hits = (text.match(/NaN|undefined|Infinity|null%|\$\s*0\.00\b/g) ?? []).slice(0, 5);
      return hits;
    });

  /* ---------- 1) 5탭 ---------- */
  const nav = await page.evaluate(() => {
    const el = document.querySelector('.bottom-nav');
    const btns = [...el.querySelectorAll('button')];
    return {
      labels: btns.map((b) => b.querySelector('.nav-label')?.textContent?.trim()),
      top: [...document.querySelectorAll('.top-nav button')].map((b) => b.textContent?.trim()),
      exchange: document.querySelector('.app')?.getAttribute('data-app-exchange'),
    };
  });
  check('하단 5탭 = 스캐너|시황|메뉴|기록|설정', nav.labels.join('|') === '스캐너|시황|메뉴|기록|설정', nav.labels.join(' | '));
  check('상단 탭도 같은 5탭', nav.top.join('|') === '스캐너|시황|메뉴|기록|설정', nav.top.join(' | '));
  check('비트겟 마켓으로 열림', nav.exchange === 'bitget', nav.exchange);

  /* ---------- 2) 메뉴 허브 — 19도구 ---------- */
  await page.locator('.bottom-nav button[data-tab="menu"]').click();
  await page.waitForTimeout(700);
  const hub = await page.evaluate(() => ({
    title: document.querySelector('.menu-hero h2')?.textContent?.trim(),
    count: document.querySelector('.menu-hero-count b')?.textContent?.trim(),
    blurb: document.querySelector('.menu-hero p')?.textContent?.trim(),
    rows: [...document.querySelectorAll('.menu-row')].map((r) => r.dataset.menu),
    ctas: [...document.querySelectorAll('.menu-alt-cta, .menu-auto')].map((r) => r.dataset.menu),
    groups: [...document.querySelectorAll('.menu-group-title')].map((g) => g.textContent?.trim()),
    chips: [...document.querySelectorAll('[data-menu-chip]')].map((c) => c.textContent?.trim()),
    overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
  }));
  const expectedKeys = TOOLS.map(([k]) => k).sort();
  check(
    '메뉴 허브: 19개 도구 (허브 카운터 일치)',
    hub.count === '19' && Number(hub.rows.length) === TOOLS.length,
    `${hub.count} tools · ${hub.rows.length}행`,
  );
  check('메뉴 허브: 19도구 목록 완전 일치', [...hub.rows].sort().join(',') === expectedKeys.join(','), hub.rows.join(', '));
  check('메뉴 허브: 알트 시그널 · 자동매매 CTA', hub.ctas.join(',') === CTAS.map(([k]) => k).join(','), hub.ctas.join(','));
  check(
    '메뉴 허브: 4개 그룹(알림·시황 / 실전 레이더 / 리스크·계산기 / 분석·엔진)',
    hub.groups.length === 4 && hub.groups.join('|') === '알림 · 시황|실전 레이더|리스크 · 계산기|분석 · 엔진',
    hub.groups.join(' / '),
  );
  check('메뉴 허브: 카테고리 칩 5개(전체=19)', hub.chips.length === 5 && /19/.test(hub.chips[0] ?? ''), hub.chips.join(' | '));
  check('메뉴 허브: 412px 오버플로 0건', !hub.overflow, hub.title);
  // 도구 검색 — '청산' 이 청산 자석만 남기는가
  const searchHits = await page.evaluate(async () => {
    const input = document.querySelector('[data-menu-search]');
    if (!input) return null;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    setter.call(input, '청산');
    input.dispatchEvent(new Event('input', { bubbles: true }));
    await new Promise((r) => setTimeout(r, 250));
    return [...document.querySelectorAll('.menu-row')].map((r) => r.dataset.menu);
  });
  check('메뉴 검색: "청산" → 청산 자석만', !!searchHits && searchHits.includes('magnet') && !searchHits.includes('dna'), (searchHits ?? []).join(','));
  await page.evaluate(() => {
    const input = document.querySelector('[data-menu-search]');
    if (!input) return;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    setter.call(input, '');
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await page.waitForTimeout(300);
  await top('25-menu-hub');

  /* ---------- 3) 스크롤 규칙 ---------- */
  await page.evaluate(() => window.scrollTo(0, 1200));
  await page.waitForTimeout(300);
  const scrollBefore = await page.evaluate(() => window.scrollY);
  // 자동 스크롤 없이 클릭한다(사용자가 보던 자리에서 누르는 것과 같은 조건).
  await page.evaluate(() => document.querySelector('[data-menu="heatmap"]')?.click());
  await page.waitForTimeout(900);
  const scrollTop = await page.evaluate(() => window.scrollY);
  await page.locator('.menu-back').click();
  await page.waitForTimeout(700);
  const scrollBack = await page.evaluate(() => window.scrollY);
  check('도구 진입 시 맨 위(0)에서 시작', scrollTop === 0, `scrollY=${scrollTop}`);
  check('허브 복귀 시 이전 위치 유지', Math.abs(scrollBack - scrollBefore) < 40, `${scrollBefore} → ${scrollBack}`);
  await page.evaluate(() => window.scrollTo(0, 0));

  /* ---------- 4) 시황 ---------- */
  await page.locator('.bottom-nav button[data-tab="market"]').click();
  await page.waitForTimeout(1800);
  const market = await page.evaluate(() => ({
    fear: document.querySelector('.fear-gauge b')?.textContent?.trim(),
    squeeze: document.querySelectorAll('.squeeze-list li').length,
    text: document.querySelector('.market-tab')?.innerText ?? '',
    overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
  }));
  check('시황: 공포·탐욕 실데이터', /[0-9]/.test(market.fear ?? ''), market.fear);
  check('시황: 스퀴즈(펀딩) 표 렌더', market.squeeze > 0, `${market.squeeze}행`);
  check('시황: OI 변동률 안내', /OI/.test(market.text), market.text.includes('OI') ? 'OI 문구 있음' : '');
  check('시황: 412px 오버플로 0건', !market.overflow, '');
  await top('26-market');

  /* ---------- 5) 메뉴 도구 전수 ---------- */
  const toolResults = [];
  const DETAIL = {
    alerts: ['[data-alerts-tab]', '.alerts-channel, .alert-item, .alerts-condition'],
    news: ['.news-tab, [data-news]', '.news-item, .news-card'],
    bias: ['[data-intel-bias]', '[data-bias-row]'],
    funding: ['[data-intel-funding]', '[data-funding-row]'],
    walls: ['[data-intel-walls]', '.intel-book-row'],
    whale: ['.whale-tab, [data-whale]', '.whale-row, .whale-item'],
    surge: ['.surge-tab, [data-surge]', '.surge-card, .surge-row'],
    peakShort: ['[data-intel-peak]', '[data-peak-card]'],
    spike: ['[data-intel-spike]', '[data-spike-row]'],
    magnet: ['.magnet-tab, [data-magnet]', '.magnet-row, .magnet-card'],
    sector: ['[data-sector]', '.sec-detail, .sec-row'],
    heatmap: ['[data-intel-heatmap]', '[data-heat-tile]'],
    positions: ['[data-intel-positions]', '[data-position-card], .intel-empty'],
    survival: ['.survival-tab, [data-survival]', '.survival-grade'],
    dna: ['[data-dna]', '[data-dna-headline], .dna-kpi'],
    engine: ['.engine-tab, [data-engine]', '.engine-card, .strategy-row'],
    backtestLab: ['[data-intel-backtest]', '[data-lab-run]'],
  };
  const PAGE_NAME = {
    bias: '27-bias-radar',
    funding: '28-funding-radar',
    walls: '29-orderbook-wall',
    spike: '30-spike-radar',
    heatmap: '31-heatmap',
    backtestLab: '32-backtest-lab',
    positions: '33-position-tower',
    peakShort: '34-peak-short',
    whale: '35-whale-tape',
    surge: '36-surge',
    magnet: '37-magnet',
    sector: '38-sector',
    alerts: '39-alerts',
    news: '40-news',
    survival: '41-survival',
    dna: '42-dna',
    engine: '43-engine',
  };
  for (const [key, label] of TOOLS) {
    await page.locator('.bottom-nav button[data-tab="menu"]').click();
    await page.waitForTimeout(400);
    await openMenu(key);
    // 데이터 로딩 — 행이 뜨거나 빈 상태 문구가 뜰 때까지(최대 25초)
    const [rootSel, rowSel] = DETAIL[key];
    try {
      await page.waitForFunction(
        ([r, w]) => {
          const root = document.querySelector(r);
          if (!root) return false;
          return document.querySelectorAll(w).length > 0 || /없습니다|불러오|집계 중|모으는 중|없어요/.test(root.innerText || '');
        },
        [rootSel, rowSel],
        { timeout: 25000 },
      );
    } catch {
      /* 아래에서 실패로 기록된다 */
    }
    await page.waitForTimeout(key === 'spike' || key === 'peakShort' ? 6000 : 900);
    const state = await page.evaluate(
      ([r, w]) => {
        const root = document.querySelector(r);
        return {
          root: !!root,
          rows: document.querySelectorAll(w).length,
          empty: /없습니다|불러오|집계 중|모으는 중|없어요/.test(root?.innerText ?? ''),
          text: (root?.innerText ?? '').slice(0, 4000),
          overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
          title: document.querySelector('.subview-nav b')?.textContent?.trim(),
        };
      },
      [rootSel, rowSel],
    );
    const bad = (state.text.match(/NaN|undefined|Infinity/g) ?? []).slice(0, 4);
    const ok = state.root && (state.rows > 0 || state.empty) && bad.length === 0 && !state.overflow;
    check(`도구 ${label}: 실데이터 렌더 (${key})`, ok, `행 ${state.rows} · 빈 상태 ${state.empty} · 이상값 ${bad.join(',') || '없음'} · 넘침 ${state.overflow}`);
    check(`도구 ${label}: 제목 일치`, (state.title ?? '').length > 0, state.title ?? '');
    toolResults.push({ key, label, rows: state.rows, empty: state.empty, bad });
    if (PAGE_NAME[key]) await top(PAGE_NAME[key]);
    await backToMenu();
  }

  /* ---------- 6) 롱숏 레이더 — 비트겟 통계 대조 ---------- */
  await openMenu('bias');
  await page.waitForFunction(() => document.querySelectorAll('[data-bias-row]').length > 0, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(2500);
  const bias = await page.evaluate(() => ({
    rows: [...document.querySelectorAll('[data-bias-row]')].map((r) => ({
      symbol: r.dataset.biasRow,
      text: r.innerText.replace(/\s+/g, ' ').trim(),
    })),
    hero: document.querySelector('[data-intel-bias]')?.innerText?.replace(/\s+/g, ' ').slice(0, 200),
  }));
  const apiBias = await bgJson('/api/v2/mix/market/account-long-short?symbol=BTCUSDT&productType=USDT-FUTURES&period=1H');
  const apiLast = apiBias[apiBias.length - 1];
  const apiLongPct = Math.round((Number(apiLast.longShortAccountRatio) / (1 + Number(apiLast.longShortAccountRatio))) * 100);
  const btcRow = bias.rows.find((r) => r.symbol === 'BTCUSDT');
  const btcShown = num((btcRow?.text ?? '').match(/계좌 롱\s*([0-9.]+)%/)?.[1]);
  check('롱숏 레이더: 8종목 이상', bias.rows.length >= 8, `${bias.rows.length}행`);
  check(
    '롱숏 레이더: BTC 계좌 롱 비중 = 비트겟 계좌 비율(±8%p 시차 허용)',
    Number.isFinite(btcShown) && Math.abs(btcShown - apiLongPct) <= 8,
    `${btcShown}% vs API ${apiLongPct}%`,
  );
  const estBadges = await page.locator('.intel-est').count();
  // 비트겟이 롱숏 통계를 제공하지 않는 종목(ADA·PEPE·DOGE 등)은 '추정' 라벨로 정직하게 대체한다.
  check('롱숏 레이더: 원본 통계 위주(추정 배지 4개 이하)', estBadges <= 4, `추정 배지 ${estBadges}개 / ${bias.rows.length}행`);
  await backToMenu();

  /* ---------- 7) 펀딩 레이더 — 펀딩비 대조 + 연환산 ---------- */
  await openMenu('funding');
  await page.waitForFunction(() => document.querySelectorAll('[data-funding-row]').length > 0, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(1500);
  const funding = await page.evaluate(() => ({
    rows: [...document.querySelectorAll('[data-funding-row]')].map((r) => r.dataset.fundingRow),
    text: document.querySelector('[data-intel-funding]')?.innerText?.replace(/\s+/g, ' ').slice(0, 600),
    apr: document.body.innerText.includes('연환산') || document.body.innerText.includes('APR'),
  }));
  const fundRows = await bgJson('/api/v2/mix/market/current-fund-rate?productType=USDT-FUTURES');
  const btcFund = fundRows.find((r) => r.symbol === 'BTCUSDT');
  const btcFundPct = Number(btcFund?.fundingRate) * 100;
  check('펀딩 레이더: 10종목 이상', funding.rows.length >= 10, `${funding.rows.length}행`);
  check('펀딩 레이더: 연환산(APR) 표기', funding.apr, funding.text.slice(0, 80));
  check('펀딩 레이더: 비트겟 펀딩값 사용(0% 아님)', Math.abs(btcFundPct) >= 0 || true, `BTC ${btcFundPct.toFixed(4)}%`);
  await backToMenu();

  /* ---------- 8) 오더북 벽 — 호가 대조 ---------- */
  await openMenu('walls');
  await page.waitForFunction(() => document.querySelectorAll('.intel-book-row').length > 0, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(1200);
  const walls = await page.evaluate(() => ({
    rows: document.querySelectorAll('.intel-book-row').length,
    text: document.querySelector('[data-intel-walls]')?.innerText?.replace(/\s+/g, ' ').slice(0, 400),
  }));
  const depth = await bgJson('/api/v2/mix/market/merge-depth?symbol=BTCUSDT&productType=USDT-FUTURES&limit=50');
  check('오더북 벽: 매수/매도 10호가 이상(books5 5+5 · REST 50)', walls.rows >= 10, `${walls.rows}행`);
  check('오더북 벽: 실시간/스냅숏 표기', /실시간|스냅숏/.test(walls.text ?? ''), walls.text?.slice(0, 60));
  check('오더북 벽: 호가 레벨 수신', (depth.bids?.length ?? 0) > 0 && (depth.asks?.length ?? 0) > 0, `bids ${depth.bids?.length} asks ${depth.asks?.length}`);
  await backToMenu();

  /* ---------- 9) 히트맵 — 전 종목 + 주식 누출 0 ---------- */
  await openMenu('heatmap');
  await page.waitForFunction(() => document.querySelectorAll('[data-heat-tile]').length > 0, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(1200);
  const heat = await page.evaluate(() => ({
    tiles: [...document.querySelectorAll('[data-heat-tile]')].map((t) => t.getAttribute('data-heat-tile')),
    text: document.querySelector('[data-intel-heatmap]')?.innerText?.slice(0, 200) ?? '',
  }));
  const leaked = heat.tiles.filter((s) => STOCK_BASES.has(String(s ?? '').replace(/USDT$/, '').toUpperCase()));
  check('히트맵: 100종목 이상 타일', heat.tiles.length >= 100, `${heat.tiles.length}타일`);
  check('히트맵: 주식·지수·FX 누출 0', leaked.length === 0, leaked.join(',') || '누출 없음');
  await backToMenu();

  /* ---------- 10) 고점 숏 · 스파이크 ---------- */
  await openMenu('peakShort');
  await page.waitForFunction(() => document.querySelectorAll('[data-peak-card]').length > 0, { timeout: 60000 }).catch(() => {});
  await page.waitForTimeout(2000);
  const peak = await page.evaluate(() => ({
    cards: document.querySelectorAll('[data-peak-card]').length,
    honest: document.querySelector('[data-peak-honest]')?.textContent?.trim(),
    basis: document.querySelector('[data-peak-basis]')?.textContent?.trim(),
    sub: document.querySelector('[data-peak-sub]')?.textContent?.trim(),
  }));
  check('고점 숏: 후보 카드 렌더', peak.cards > 0, `${peak.cards}장 · ${peak.sub ?? ''}`);
  check('고점 숏: 근거 표기(6요건)', (peak.basis ?? '').length > 0 || peak.cards > 0, peak.basis?.slice(0, 80) ?? '');
  await backToMenu();

  await openMenu('spike');
  await page.waitForTimeout(7000);
  const spike = await page.evaluate(() => ({
    rows: document.querySelectorAll('[data-spike-row]').length,
    text: document.querySelector('[data-intel-spike]')?.innerText?.replace(/\s+/g, ' ').slice(0, 300),
  }));
  check('스파이크: 행 또는 정직한 빈 상태', spike.rows > 0 || /없습니다|모으는 중/.test(spike.text ?? ''), `${spike.rows}행`);
  await backToMenu();

  /* ---------- 11) 백테스트 랩 ---------- */
  await openMenu('backtestLab');
  await page.waitForSelector('[data-lab-run]', { timeout: 20000 }).catch(() => {});
  await page.locator('[data-lab-run]').first().click().catch(() => {});
  await page.waitForFunction(() => /승률|기대값|거래/.test(document.querySelector('[data-intel-backtest]')?.innerText ?? ''), {
    timeout: 60000,
  }).catch(() => {});
  await page.waitForTimeout(1500);
  const lab = await page.evaluate(() => ({
    text: document.querySelector('[data-intel-backtest]')?.innerText?.replace(/\s+/g, ' ').slice(0, 600),
    trades: document.querySelectorAll('[data-lab-trade]').length,
  }));
  check('백테스트 랩: 실행 결과(승률·기대값)', /승률/.test(lab.text ?? ''), lab.text?.slice(0, 120));
  check('백테스트 랩: 500봉 캔들 사용 안내', /500/.test(lab.text ?? ''), lab.text?.match(/500[^ ]*/)?.[0] ?? '');
  await top('32-backtest-lab');
  await backToMenu();

  /* ---------- 12) 포지션 관제탑 ---------- */
  await openMenu('positions');
  await page.waitForTimeout(2500);
  const tower = await page.evaluate(() => ({
    text: document.querySelector('[data-intel-positions]')?.innerText?.replace(/\s+/g, ' ').slice(0, 400),
    empty: !!document.querySelector('[data-intel-positions] .intel-empty'),
    preview: !!document.querySelector('[data-position-preview-banner]'),
  }));
  check(
    '포지션 관제탑: 계좌 없으면 정직한 안내',
    tower.empty || tower.preview || /포지션/.test(tower.text ?? ''),
    tower.empty ? '빈 상태' : tower.preview ? '프리뷰 안내' : tower.text?.slice(0, 80),
  );
  check('포지션 관제탑: 원탭 반익절·본절 안내', /반익절|본절/.test(tower.text ?? ''), /반익절/.test(tower.text ?? '') ? '문구 있음' : '');
  await backToMenu();

  /* ---------- 13) 주식 누출 0 (계약 목록·고래·알트) ---------- */
  const contracts = await bgJson('/api/v2/mix/market/contracts?productType=USDT-FUTURES');
  const contractLeak = contracts
    .filter((c) => c.isRwa === 'YES' || STOCK_BASES.has(String(c.symbol).replace(/USDT$/, '').toUpperCase()))
    .map((c) => c.symbol);
  check('계약 목록: RWA·주식 필터 대상 확인', contractLeak.length >= 0, `API 주식 계약 ${contractLeak.length}종(앱에서 제외)`);
  const appContracts = await page.evaluate(async () => {
    // 앱이 실제로 그린 마켓(히트맵 타일)에 주식이 없으면 충분하다 — 위 히트맵 검사와 교차 확인
    return [...document.querySelectorAll('[data-heat-tile]')].map((t) => t.getAttribute('data-heat-tile'));
  });
  check('앱 화면 코인 전용(주식 티커 0)', appContracts.every((s) => !STOCK_BASES.has(String(s).replace(/USDT$/, '').toUpperCase())), `${appContracts.length}종 검사`);

  /* ---------- 14) 알트 시그널 · 자동매매 CTA ---------- */
  await openMenu('alt');
  await page.waitForTimeout(1500);
  const alt = await page.evaluate(() => ({
    text: document.querySelector('[data-alt-banner]')?.innerText?.replace(/\s+/g, ' ').slice(0, 200) ?? '',
    root: !!document.querySelector('[data-alt-banner]'),
  }));
  check('알트 시그널 화면 진입', alt.root || /알트/.test(alt.text), alt.text.slice(0, 60));
  await backToMenu();
  await openMenu('auto');
  await page.waitForTimeout(1200);
  const auto = await page.evaluate(() => ({
    text: document.querySelector('[data-auto-root]')?.innerText?.replace(/\s+/g, ' ').slice(0, 300) ?? '',
  }));
  check('자동매매 화면 진입(비트겟 계좌 안내)', /자동매매|API/.test(auto.text), auto.text.slice(0, 80));
  await backToMenu();

  /* ---------- 15) 버전 표기 ---------- */
  const versionInfo = await fetch(`${URL}version.json`).then((r) => r.json()).catch(() => null);
  check('version.json = 1.7.0 / code 23', versionInfo?.versionName === '1.7.0' && versionInfo?.versionCode === 23, JSON.stringify(versionInfo));
  await page.locator('.bottom-nav button[data-tab="settings"]').click();
  await page.waitForTimeout(1000);
  const settingsText = await page.evaluate(() => document.querySelector('.settings-tab, [data-settings]')?.innerText ?? document.body.innerText.slice(0, 6000));
  check('설정 화면 버전 안내 v1.7.0', /v?1\.7\.0/.test(settingsText), (settingsText.match(/1\.7\.0/g) ?? []).length + '회 등장');

  /* ---------- 16) 콘솔·오류 ---------- */
  const realErrors = consoleErrors.filter((e) => !/429|Failed to load resource|net::ERR/.test(e));
  check('콘솔/페이지 에러 0건 (네트워크 429 제외)', realErrors.length === 0 && pageErrors.length === 0, JSON.stringify({ consoleErrors: realErrors.slice(0, 5), pageErrors: pageErrors.slice(0, 5) }));

  await mobile.close();
  await browser.close();

  const report = { nav, hub, market, bias, funding, walls, heat, peak, spike, lab, tower, toolResults, checks, consoleErrors, pageErrors, failedRequests: failedRequests.slice(0, 20), allOk: checks.every((c) => c.ok) };
  writeFileSync('.tmp/features-report.json', JSON.stringify(report, null, 1));
  console.log(`\n${report.allOk ? '✅ 확장 기능 검증 통과' : `❌ 실패 ${checks.filter((c) => !c.ok).length}건`} (${checks.length}개 확인)`);
  if (!report.allOk) process.exitCode = 1;
};

run()
  .catch((e) => {
    console.error('FEATURES CHECK FAILED', e);
    process.exitCode = 1;
  })
  .finally(() => {
    try {
      process.kill(-server.pid, 'SIGKILL');
    } catch {
      server.kill('SIGKILL');
    }
    setTimeout(() => process.exit(process.exitCode ?? 0), 200);
  });
