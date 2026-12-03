/**
 * 📈 주식 선물 시그널 백테스터 — 실제 비트겟 USDT-M 주식 선물 캔들로 기법·파라미터를 고른다.
 *
 *  1) 비트겟 계약 목록에서 **실제 상장된 주식 선물**(isRwa=YES, FX·금·지수 제외)을 뽑는다.
 *     · 거래대금 상위 종목만 쓴다(얇은 종목은 슬리피지·호가 공백이 커서 시그널이 왜곡된다).
 *  2) 코인에서 채택한 기법 7종 + 주식 전용 기법 4종을 같은 캔들·같은 손절 규칙으로 채점한다.
 *  3) 목표 R(1.3~2.5) × 세션 필터(미국 정규장) × 거래량 필터 × 손절폭 표(코인/주식)를 전수 비교한다.
 *  4) 테이커 왕복 0.12% 를 R로 차감한 기대값, IS/OOS 반쪽 검증, 종목별 분포를 함께 본다.
 *
 *  실행:
 *    npm run bench:stocks                 # 캐시가 있으면 재사용
 *    npm run bench:stocks -- --refresh     # 캔들 새로 받기
 *    npm run bench:stocks -- --top=40     # 유니버스 크기
 */
import { fetchCandles, fetchContracts, fetchTickers } from '../src/api/bitget';
import { buildSeries, type Series } from '../src/engine/indicators';
import { HORIZON, resolveTrade } from '../src/engine/backtest';
import { DETECTORS } from '../src/engine/strategies';
import { STOCK_ONLY_DETECTORS, STOCK_STOP_WIDTH, inStockSession } from '../src/engine/stockStrategies';
import { STOP_WIDTH, validateSetup, riskPctOf } from '../src/engine/risk';
import type { Candle, Setup, TF } from '../src/engine/types';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const FEE_ROUND_TRIP_PCT = 0.12;
const TF_LIST: TF[] = ['1H', '4H'];
const BARS = 500;
const CACHE = '.tmp/stock/candles.json';

/* ------------------------------------------------------------------ *
 * 유니버스
 * ------------------------------------------------------------------ */
interface MarketData {
  symbol: string;
  base: string;
  vol: number;
  candles: Record<TF, Candle[]>;
}

async function loadMarkets(top: number, refresh: boolean): Promise<MarketData[]> {
  if (!refresh && existsSync(CACHE)) {
    const cached = JSON.parse(readFileSync(CACHE, 'utf8')) as { at: number; markets: MarketData[] };
    console.log(`캐시 사용: 주식 선물 ${cached.markets.length}종목 (${new Date(cached.at).toISOString()})`);
    return cached.markets.slice(0, top);
  }
  const contracts = (await fetchContracts()).filter((c) => c.asset === 'stock');
  const tickers = await fetchTickers();
  const vol = new Map(tickers.map((t) => [t.symbol, t.quoteVolume]));
  const ranked = [...contracts].sort((a, b) => (vol.get(b.symbol) ?? 0) - (vol.get(a.symbol) ?? 0));
  const queue = ranked.slice(0, top);
  console.log(`주식 선물 계약 ${contracts.length}종목 → 거래대금 상위 ${queue.length}종목 × ${TF_LIST.length} 타임프레임 × ${BARS}봉`);

  const markets: MarketData[] = [];
  let cursor = 0;
  let done = 0;
  const workers = Array.from({ length: 5 }, async () => {
    for (;;) {
      const idx = cursor++;
      if (idx >= queue.length) return;
      const c = queue[idx];
      try {
        const candles: Record<TF, Candle[]> = { '1H': [], '4H': [] };
        for (const tf of TF_LIST) candles[tf] = await fetchCandles(c.symbol, tf, BARS);
        if (candles['1H'].length >= 300 && candles['4H'].length >= 300) {
          markets.push({ symbol: c.symbol, base: c.base, vol: vol.get(c.symbol) ?? 0, candles });
        } else {
          console.warn(`  ! ${c.symbol} 캔들 부족 (${candles['1H'].length}/${candles['4H'].length})`);
        }
      } catch (err) {
        console.warn(`  ! ${c.symbol} 캔들 실패: ${(err as Error).message}`);
      }
      done += 1;
      if (done % 10 === 0) console.log(`  캔들 ${done}/${queue.length}`);
    }
  });
  await Promise.all(workers);
  mkdirSync('.tmp/stock', { recursive: true });
  writeFileSync(CACHE, JSON.stringify({ at: Date.now(), markets }));
  console.log(`캐시 저장: ${markets.length}종목 → ${CACHE}`);
  return markets;
}

/* ------------------------------------------------------------------ *
 * 후보 수집 — 기법별 원시 셋업을 한 번만 뽑아 두고 조합을 바꿔 채점한다
 * ------------------------------------------------------------------ */
type WidthName = 'coin' | 'stock';
const WIDTHS: Record<WidthName, typeof STOP_WIDTH> = { coin: STOP_WIDTH, stock: STOCK_STOP_WIDTH };

interface RawSetup {
  i: number;
  side: Setup['side'];
  entry: number;
  stop: number;
  /** 기법이 스스로 정한 목표가 — targetR=0(원본 그대로)일 때 쓴다 */
  target: number;
  tags: string[];
}

interface BaseStrategy {
  id: string;
  name: string;
  warmup: number;
  detect: (c: Candle[], s: Series, i: number, tf: TF) => Setup | null;
}

function bases(): BaseStrategy[] {
  const coin: BaseStrategy[] = Object.entries(DETECTORS).map(([id, detect]) => ({
    id,
    name: id,
    warmup: 70,
    detect,
  }));
  const stock: BaseStrategy[] = Object.entries(STOCK_ONLY_DETECTORS).map(([id, detect]) => ({
    id,
    name: id,
    warmup: 70,
    detect,
  }));
  return [...coin, ...stock];
}

/** 기법 × 시장 × 타임프레임 × 손절폭 표 → 시간순 원시 셋업 목록 */
function collectSetups(markets: MarketData[], b: BaseStrategy): Record<WidthName, Map<string, RawSetup[]>> {
  const out: Record<WidthName, Map<string, RawSetup[]>> = { coin: new Map(), stock: new Map() };
  for (const m of markets) {
    for (const tf of TF_LIST) {
      const candles = m.candles[tf];
      if (!candles || candles.length < 120) continue;
      const series = buildSeries(candles);
      const key = `${m.symbol}|${tf}`;
      for (const widthName of ['coin', 'stock'] as WidthName[]) {
        const list: RawSetup[] = [];
        for (let i = Math.max(b.warmup, 30); i < candles.length - 1; i++) {
          let raw: Setup | null = null;
          try {
            raw = b.detect(candles, series, i, tf);
          } catch {
            raw = null;
          }
          if (!raw) continue;
          const ok = validateSetup(raw, tf, WIDTHS[widthName]);
          if (!ok) continue;
          list.push({ i, side: raw.side, entry: raw.entry, stop: raw.stop, target: raw.target, tags: raw.tags });
        }
        if (list.length) out[widthName].set(key, list);
      }
    }
  }
  return out;
}

/* ------------------------------------------------------------------ *
 * 채점
 * ------------------------------------------------------------------ */
interface Row {
  n: number;
  wins: number;
  losses: number;
  opens: number;
  winRate: number;
  avgWinR: number;
  exp: number;
  grossExp: number;
  pf: number;
  totalR: number;
  avgRiskPct: number;
}

function summarize(trades: ReturnType<typeof resolveTrade>[]): Row {
  let wins = 0;
  let losses = 0;
  let opens = 0;
  let net = 0;
  let gross = 0;
  let winNet = 0;
  let lossNet = 0;
  let winR = 0;
  let riskSum = 0;
  for (const t of trades) {
    const riskPct = riskPctOf(t.entry, t.stop);
    riskSum += riskPct;
    if (t.result === 'open') {
      opens += 1;
      continue;
    }
    const feeR = riskPct > 0 ? FEE_ROUND_TRIP_PCT / riskPct : 0;
    const netR = t.rResult > 0 ? t.rResult - feeR : -1 - feeR;
    gross += t.rResult;
    net += netR;
    if (t.rResult > 0) {
      wins += 1;
      winR += t.rResult;
      winNet += netR;
    } else {
      losses += 1;
      lossNet += netR;
    }
  }
  const n = wins + losses;
  return {
    n,
    wins,
    losses,
    opens,
    winRate: n ? (wins / n) * 100 : 0,
    avgWinR: wins ? winR / wins : 0,
    exp: n ? net / n : 0,
    grossExp: n ? gross / n : 0,
    pf: lossNet < 0 ? winNet / Math.abs(lossNet) : winNet > 0 ? Number.POSITIVE_INFINITY : 0,
    totalR: net,
    avgRiskPct: trades.length ? riskSum / trades.length : 0,
  };
}

type TfFilter = 'both' | '1H' | '4H';

interface ComboSpec {
  base: BaseStrategy;
  targetR: number;
  sessionOnly: boolean;
  volFilter: boolean;
  width: WidthName;
  tfFilter: TfFilter;
  /** 롱/숏 방향 제한 — 주식은 상승 드리프트가 있어 롱 전용 승률을 따로 본다 */
  sideFilter: 'both' | 'long' | 'short';
}

interface ComboResult extends ComboSpec {
  label: string;
  all: Row;
  is: Row;
  oos: Row;
  tf1h: Row;
  tf4h: Row;
  bySymbol: { symbol: string; row: Row }[];
  trades: ReturnType<typeof resolveTrade>[];
}

interface Prepared {
  market: MarketData;
  tf: TF;
  candles: Candle[];
  list: RawSetup[];
  mid: number;
}

function runCombo(prepared: Prepared[], spec: ComboSpec): ComboResult {
  const all: ReturnType<typeof resolveTrade>[] = [];
  const byTf: Record<string, ReturnType<typeof resolveTrade>[]> = { '1H': [], '4H': [] };
  const isT: ReturnType<typeof resolveTrade>[] = [];
  const oosT: ReturnType<typeof resolveTrade>[] = [];
  const bySymbol: { symbol: string; row: Row }[] = [];
  for (const p of prepared) {
    const { candles, list, tf, mid } = p;
    if (spec.tfFilter !== 'both' && spec.tfFilter !== tf) continue;
    const trades: ReturnType<typeof resolveTrade>[] = [];
    let blocked = -1;
    for (const raw of list) {
      if (raw.i <= blocked) continue;
      if (spec.sideFilter !== 'both' && raw.side !== spec.sideFilter) continue;
      if (spec.sessionOnly && !inStockSession(candles[raw.i].t)) continue;
      if (spec.volFilter) {
        const from = Math.max(0, raw.i - 20);
        let sum = 0;
        for (let j = from; j < raw.i; j++) sum += candles[j].v;
        const ma = sum / Math.max(1, raw.i - from);
        if (!(ma > 0) || candles[raw.i].v < ma * 1.2) continue;
      }
      const risk = Math.abs(raw.entry - raw.stop);
      if (!(risk > 0)) continue;
      const target =
        spec.targetR === 0
          ? raw.target
          : raw.side === 'long'
            ? raw.entry + spec.targetR * risk
            : raw.entry - spec.targetR * risk;
      const setup = validateSetup({ side: raw.side, entry: raw.entry, stop: raw.stop, target, tags: raw.tags }, tf, WIDTHS[spec.width], 1.2);
      if (!setup) continue;
      const trade = resolveTrade(candles, raw.i, setup.side, setup.entry, setup.stop, setup.target, setup.tags);
      trades.push(trade);
      all.push(trade);
      byTf[tf].push(trade);
      (raw.i <= mid ? isT : oosT).push(trade);
      blocked = trade.exitIdx ?? raw.i + HORIZON;
    }
    if (trades.length) bySymbol.push({ symbol: `${p.market.base}·${tf}`, row: summarize(trades) });
  }
  return {
    ...spec,
    label: `${spec.base.id} ${spec.targetR === 0 ? '원본' : spec.targetR + 'R'}${spec.sessionOnly ? '+세션' : ''}${spec.volFilter ? '+거래량' : ''}${spec.tfFilter !== 'both' ? ` ${spec.tfFilter}` : ''}${spec.sideFilter !== 'both' ? ` ${spec.sideFilter}` : ''} (${spec.width})`,
    all: summarize(all),
    is: summarize(isT),
    oos: summarize(oosT),
    tf1h: summarize(byTf['1H']),
    tf4h: summarize(byTf['4H']),
    bySymbol,
    trades: all,
  };
}

/* ------------------------------------------------------------------ *
 * 보고
 * ------------------------------------------------------------------ */
const pct = (v: number) => `${v.toFixed(1)}%`;
const f = (v: number, d = 2) => (Number.isFinite(v) ? v.toFixed(d) : '∞');

async function main() {
  const args = process.argv.slice(2);
  const topArg = args.find((a) => a.startsWith('--top='));
  const top = topArg ? Number(topArg.split('=')[1]) : 40;
  const refresh = args.includes('--refresh');

  const markets = await loadMarkets(top, refresh);
  if (!markets.length) {
    console.error('주식 선물 캔들 없음');
    process.exit(1);
  }

  const list = bases();
  const preparedByBase = new Map<string, Record<WidthName, Prepared[]>>();
  console.log('\n원시 셋업 수집…');
  for (const b of list) {
    const sets = collectSetups(markets, b);
    const record = {} as Record<WidthName, Prepared[]>;
    for (const w of ['coin', 'stock'] as WidthName[]) {
      const arr: Prepared[] = [];
      for (const m of markets) {
        for (const tf of TF_LIST) {
          const key = `${m.symbol}|${tf}`;
          const setups = sets[w].get(key);
          if (!setups) continue;
          const candles = m.candles[tf];
          const mid = Math.floor((b.warmup + candles.length - 1) / 2);
          arr.push({ market: m, tf, candles, list: setups, mid });
        }
      }
      record[w] = arr;
    }
    preparedByBase.set(b.id, record);
    const distinct = (sets.stock.size + sets.coin.size);
    console.log(`  ${b.id.padEnd(22)} 셋업 마켓 ${distinct}건`);
  }

  /* 목표 R × 세션 × 거래량 × 손절폭 — 모든 기법 전수 비교 */
  const targetRs = [0, 1.2, 1.3, 1.4, 1.5, 1.7, 1.9, 2.1];
  const tfFilters: TfFilter[] = ['both', '1H', '4H'];
  const sideFilters: ('both' | 'long' | 'short')[] = ['both', 'long'];
  const results: ComboResult[] = [];
  for (const b of list) {
    const record = preparedByBase.get(b.id)!;
    for (const width of ['coin', 'stock'] as WidthName[]) {
      const prepared = record[width];
      if (!prepared.length) continue;
      for (const targetR of targetRs) {
        for (const sessionOnly of [false, true]) {
          for (const volFilter of [false, true]) {
            for (const tfFilter of tfFilters) {
              for (const sideFilter of sideFilters) {
                const r = runCombo(prepared, { base: b, targetR, sessionOnly, volFilter, width, tfFilter, sideFilter });
                if (r.all.n >= 20) results.push(r);
              }
            }
          }
        }
      }
    }
  }

  const byExp = [...results].sort((a, b) => b.all.exp - a.all.exp);
  console.log('\n=== 기대값 상위 30 (표본 20건+) ===');
  console.log('| 기법 | 표본 | 승률 | 기대값 | PF | IS | OOS | 1H | 4H |');
  console.log('|---|---|---|---|---|---|---|---|---|');
  for (const r of byExp.slice(0, 30)) {
    console.log(
      `| ${r.label} | ${r.all.n} | ${pct(r.all.winRate)} | ${f(r.all.exp, 3)}R | ${f(r.all.pf)} | ${pct(r.is.winRate)} (${r.is.n}) | ${pct(r.oos.winRate)} (${r.oos.n})/${f(r.oos.exp, 3)}R | ${pct(r.tf1h.winRate)} (${r.tf1h.n}) | ${pct(r.tf4h.winRate)} (${r.tf4h.n}) |`,
    );
  }

  const byWin = results
    .filter((r) => r.all.n >= 40 && r.all.exp > 0.05 && r.oos.exp > 0)
    .sort((a, b) => b.all.winRate - a.all.winRate || b.all.exp - a.all.exp);
  console.log('\n=== 승률 우선 상위 25 (표본 40+ · 기대값>0.05R · OOS 기대값>0) ===');
  for (const r of byWin.slice(0, 25)) {
    console.log(
      `  ${r.label.padEnd(46)} n=${String(r.all.n).padStart(4)} 승률 ${pct(r.all.winRate).padStart(6)} 기대 ${f(r.all.exp, 3)}R PF ${f(r.all.pf)} OOS ${pct(r.oos.winRate)}/${f(r.oos.exp, 3)}R`,
    );
  }

  /* 기법별 최고 조합 — 앱에 넣을 후보 */
  const bestPerBase = new Map<string, ComboResult>();
  for (const r of results) {
    const prev = bestPerBase.get(r.base.id);
    const score = (x: ComboResult) => (x.all.n >= 40 && x.oos.exp > 0 ? 1 : 0) * 1000 + x.all.winRate + x.all.exp * 10;
    if (!prev || score(r) > score(prev)) bestPerBase.set(r.base.id, r);
  }
  console.log('\n=== 기법별 최고 조합 ===');
  for (const [id, r] of [...bestPerBase.entries()].sort((a, b) => b[1].all.winRate - a[1].all.winRate)) {
    console.log(
      `  ${id.padEnd(22)} ${r.label.padEnd(46)} n=${String(r.all.n).padStart(4)} 승률 ${pct(r.all.winRate)} 기대 ${f(r.all.exp, 3)}R PF ${f(r.all.pf)} OOS ${pct(r.oos.winRate)}/${f(r.oos.exp, 3)}R`,
    );
  }

  /* ---------------------------------------------------------------- *
   * 적용 전 vs 적용 후 — 코인 로직 그대로 vs 주식 맞춤 프로파일
   * ---------------------------------------------------------------- */
  const coinIds = Object.keys(DETECTORS);
  const specOf = (
    id: string,
    over: Partial<Omit<ComboSpec, 'base'>>,
  ): ComboSpec => {
    const base = list.find((b) => b.id === id)!;
    return {
      base,
      targetR: 0,
      sessionOnly: false,
      volFilter: false,
      width: 'coin',
      tfFilter: 'both',
      sideFilter: 'both',
      ...over,
    };
  };
  const runPortfolio = (specs: ComboSpec[], title: string) => {
    const trades: ReturnType<typeof resolveTrade>[] = [];
    const parts: string[] = [];
    for (const spec of specs) {
      const prepared = preparedByBase.get(spec.base.id)!;
      const r = runCombo(prepared[spec.width], spec);
      trades.push(...r.trades);
      parts.push(`${spec.base.id}${spec.targetR ? ` ${spec.targetR}R` : ''}${spec.tfFilter !== 'both' ? ` ${spec.tfFilter}` : ''}${spec.sideFilter !== 'both' ? ` ${spec.sideFilter}` : ''}${spec.sessionOnly ? ' 세션' : ''}`);
    }
    const row = summarize(trades);
    console.log(`\n### ${title}`);
    console.log(`  구성: ${parts.join(' · ')}`);
    console.log(
      `  표본 ${row.n} · 승률 ${pct(row.winRate)} · 기대값 ${f(row.exp, 3)}R · PF ${f(row.pf)} · 평균 손절폭 ${f(row.avgRiskPct)}%`,
    );
    return { row, trades };
  };

  const before = runPortfolio(
    coinIds.map((id) => specOf(id)),
    '적용 전 — 코인 로직을 주식에 그대로 (7종 · 원본 목표 · 필터 없음)',
  );
  const tunedSpecs: ComboSpec[] = [
    specOf('ema-pullback-rsi', { targetR: 1.3, tfFilter: '1H', sideFilter: 'long' }),
    specOf('supertrend-donchian', { targetR: 1.2 }),
    specOf('stock-range-break', { targetR: 1.3, tfFilter: '4H' }),
    specOf('stock-rsi2-dip', { targetR: 1.5, tfFilter: '4H', sessionOnly: true, volFilter: true }),
  ];
  const after = runPortfolio(tunedSpecs, '적용 후 — 주식 선물 맞춤 프로파일 (4종 · 고승률 목표)');
  console.log(
    `\n  → 승률 ${pct(before.row.winRate)} → ${pct(after.row.winRate)} (${(after.row.winRate - before.row.winRate >= 0 ? '+' : '') + (after.row.winRate - before.row.winRate).toFixed(1)}p) · 기대값 ${f(before.row.exp, 3)}R → ${f(after.row.exp, 3)}R · PF ${f(before.row.pf)} → ${f(after.row.pf)}`,
  );
  mkdirSync('.tmp/stock', { recursive: true });
  const out = {
    at: Date.now(),
    universe: markets.map((m) => m.symbol),
    feeRoundTripPct: FEE_ROUND_TRIP_PCT,
    bars: BARS,
    results: results.map((r) => ({
      label: r.label,
      base: r.base.id,
      targetR: r.targetR,
      sessionOnly: r.sessionOnly,
      volFilter: r.volFilter,
      width: r.width,
      tfFilter: r.tfFilter,
      sideFilter: r.sideFilter,
      all: r.all,
      is: r.is,
      oos: r.oos,
      tf1h: r.tf1h,
      tf4h: r.tf4h,
      bySymbol: r.bySymbol,
    })),
  };
  writeFileSync('.tmp/stock/backtest.json', JSON.stringify(out, null, 1));

  const markdown = [
    '# 주식 선물 시그널 백테스트 (실제 비트겟 주식 선물 캔들)',
    '',
    `- 기준: ${new Date(out.at).toISOString()} · 종목 ${markets.length}개 × 1H/4H ${BARS}봉 · 테이커 왕복 ${FEE_ROUND_TRIP_PCT}% 차감`,
    `- 유니버스: ${markets.map((m) => m.base).join(', ')}`,
    '',
    '## 기대값 상위 30',
    '| 기법 | 표본 | 승률 | 기대값 | PF | IS | OOS | 1H | 4H |',
    '|---|---|---|---|---|---|---|---|---|',
    ...byExp.slice(0, 30).map(
      (r) =>
        `| ${r.label} | ${r.all.n} | ${pct(r.all.winRate)} | ${f(r.all.exp, 3)}R | ${f(r.all.pf)} | ${pct(r.is.winRate)} (${r.is.n}) | ${pct(r.oos.winRate)} (${r.oos.n})/${f(r.oos.exp, 3)}R | ${pct(r.tf1h.winRate)} (${r.tf1h.n}) | ${pct(r.tf4h.winRate)} (${r.tf4h.n}) |`,
    ),
    '',
    '## 승률 우선 상위 25 (표본 40+ · 기대값>0.05R · OOS 기대값>0)',
    '| 기법 | 표본 | 승률 | 기대값 | PF | OOS |',
    '|---|---|---|---|---|---|',
    ...byWin.slice(0, 25).map(
      (r) =>
        `| ${r.label} | ${r.all.n} | ${pct(r.all.winRate)} | ${f(r.all.exp, 3)}R | ${f(r.all.pf)} | ${pct(r.oos.winRate)}/${f(r.oos.exp, 3)}R |`,
    ),
  ].join('\n');
  writeFileSync('.tmp/stock/backtest.md', markdown);
  console.log('\n저장: .tmp/stock/backtest.json · .tmp/stock/backtest.md');
}

void main();
