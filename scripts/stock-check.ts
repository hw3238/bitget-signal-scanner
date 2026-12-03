/**
 * 📈 주식 선물 시그널 검증 (실행: npm run check:stocks)
 *
 *  1) 유니버스 — 비트겟 계약에서 주식 선물(stock)·코인(crypto) 분리가 맞는지, FX·금·지수는 빠지는지
 *  2) 프로파일 — 주식 4종 기법의 타임프레임·방향·세션·목표 R 규칙이 실제 감지기에서 지켜지는지
 *  3) 엔진 — 실제 주식 캔들로 analyzeSymbol 을 돌려 시그널의 자산·손익비·전략 id 를 검사
 *  4) 코인 무영향 — 같은 코드로 코인을 분석했을 때 주식 기법이 섞이지 않는지
 */
import { fetchCandles, fetchContracts, fetchTickers } from '../src/api/bitget';
import { analyzeSymbol } from '../src/engine/backtest';
import { buildSeries } from '../src/engine/indicators';
import { pickPrioritySymbols, pickUniverse } from '../src/engine/universe';
import { STRATEGIES } from '../src/engine/types';
import {
  STOCK_MIN_RR,
  STOCK_PROFILE_DETECTORS,
  STOCK_STRATEGIES,
  inStockSession,
} from '../src/engine/stockStrategies';
import type { Candle, TF } from '../src/engine/types';

let pass = 0;
const fails: string[] = [];
function check(name: string, ok: boolean, detail = '') {
  if (ok) {
    pass += 1;
    console.log(`PASS  ${name}${detail ? ` — ${detail}` : ''}`);
  } else {
    fails.push(name);
    console.log(`FAIL  ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

async function main() {
  const [contracts, tickers] = await Promise.all([fetchContracts(), fetchTickers()]);

  /* ---------------- 1) 유니버스 ---------------- */
  const stocks = contracts.filter((c) => c.asset === 'stock');
  const fx = contracts.filter((c) => c.asset === 'fx');
  check('계약 목록에 주식 선물이 있다', stocks.length >= 20, `${stocks.length}종목`);
  check('FX·금·지수는 주식으로 분류되지 않는다', fx.length === 0, `fx ${fx.length}건`);
  check(
    '주식 계약은 모두 RWA 이고 USDT 심볼',
    stocks.every((c) => c.isRwa && c.symbol.endsWith('USDT')),
    stocks.slice(0, 4).map((c) => c.symbol).join(','),
  );
  const uni = pickUniverse(contracts, tickers);
  const uniStocks = uni.filter((c) => c.asset === 'stock');
  check('스캔 유니버스에 주식 선물이 포함된다', uniStocks.length > 0 && uniStocks.length <= 36, `${uniStocks.length}종목`);
  const pri = pickPrioritySymbols(contracts, tickers, []);
  check(
    '1차 큐에 대표 주식이 들어간다',
    pri.tier1.includes('NVDAUSDT') || pri.tier1.includes('TSLAUSDT'),
    pri.tier1.slice(-6).join(','),
  );
  check('NVDA·TSLA 시세가 있다', tickers.some((t) => t.symbol === 'NVDAUSDT') && tickers.some((t) => t.symbol === 'TSLAUSDT'));

  /* ---------------- 2) 프로파일 규칙 ---------------- */
  check('주식 기법 4종', STOCK_STRATEGIES.length === 4, STOCK_STRATEGIES.map((s) => s.id).join(','));
  check(
    '주식 기법 id 는 코인 기법과 겹치지 않는다',
    STOCK_STRATEGIES.every((s) => !STRATEGIES.some((c) => c.id === s.id)),
  );
  check('주식 전략 감지기 구성', Object.keys(STOCK_PROFILE_DETECTORS).length === STOCK_STRATEGIES.length);
  check('주식 최소 손익비 1.2R', STOCK_MIN_RR === 1.2);

  const nvda = await fetchCandles('NVDAUSDT', '4H', 300);
  const nvda1h = await fetchCandles('NVDAUSDT', '1H', 300);
  check('NVDA 4H 캔들 300봉', nvda.length >= 250, `${nvda.length}봉`);
  const series = buildSeries(nvda);
  const series1h = buildSeries(nvda1h);

  const detect = (id: string, candles: Candle[], s: ReturnType<typeof buildSeries>, tf: TF) => {
    const found: { i: number; side: string; rr: number }[] = [];
    for (let i = 210; i < candles.length; i++) {
      const setup = STOCK_PROFILE_DETECTORS[id](candles, s, i, tf);
      if (!setup) continue;
      const risk = Math.abs(setup.entry - setup.stop);
      found.push({ i, side: setup.side, rr: Math.abs(setup.target - setup.entry) / risk });
    }
    return found;
  };

  const range4h = detect('stock-range-break', nvda, series, '4H');
  const range1h = detect('stock-range-break', nvda1h, series1h, '1H');
  check('전일 레인지 돌파는 4H 전용(1H 0건)', range1h.length === 0, `1H ${range1h.length}건 · 4H ${range4h.length}건`);

  const ema4h = detect('stock-ema-pullback', nvda, series, '4H');
  const ema1h = detect('stock-ema-pullback', nvda1h, series1h, '1H');
  check('주식 눌림 반등은 1H 전용(4H 0건)', ema4h.length === 0, `1H ${ema1h.length}건`);
  check('주식 눌림 반등은 롱 전용', ema1h.every((x) => x.side === 'long'), ema1h.map((x) => x.side).join(','));

  const rsi = detect('stock-rsi2-dip', nvda, series, '4H');
  check(
    'RSI2 회귀는 미국장 세션 안에서만',
    rsi.every((x) => inStockSession(nvda[x.i].t)),
    `${rsi.length}건 · UTC ${rsi.map((x) => new Date(nvda[x.i].t).getUTCHours()).join(',')}`,
  );

  const supers = [...detect('stock-supertrend', nvda, series, '4H'), ...detect('stock-supertrend', nvda1h, series1h, '1H')];
  check(
    'SuperTrend 주식 설정 1.2R 목표',
    supers.every((x) => Math.abs(x.rr - 1.2) < 1e-6),
    supers[0] ? `rr ${supers[0].rr.toFixed(3)}` : '표본 0',
  );
  check(
    '모든 주식 셋업이 1.2R 이상',
    [range4h, ema1h, rsi, supers].flat().every((x) => x.rr >= STOCK_MIN_RR - 1e-9),
    `${[range4h, ema1h, rsi, supers].flat().length}건`,
  );

  /* ---------------- 3) 실제 엔진 ---------------- */
  let stockSignals = 0;
  let analyzed = 0;
  let adopted = 0;
  let bad = 0;
  const ids = new Set(STOCK_STRATEGIES.map((s) => s.id));
  for (const symbol of ['NVDAUSDT', 'TSLAUSDT', 'AAPLUSDT', 'METAUSDT', 'QQQUSDT']) {
    for (const tf of ['1H', '4H'] as TF[]) {
      const candles =
        symbol === 'NVDAUSDT' ? (tf === '1H' ? nvda1h : nvda) : await fetchCandles(symbol, tf, 300);
      const a = analyzeSymbol(symbol, symbol.replace(/USDT$/, ''), 'stock', tf, candles);
      if (!a) continue;
      analyzed += 1;
      if (a.activeStrategyId) adopted += 1;
      if (a.activeStrategyId && !ids.has(a.activeStrategyId)) {
        bad += 1;
        console.log(`  ! ${symbol} ${tf} 채택 전략이 주식 기법이 아님: ${a.activeStrategyId}`);
      }
      for (const s of a.signals) {
        stockSignals += 1;
        const ok =
          s.asset === 'stock' &&
          ids.has(s.strategyId) &&
          s.rr >= STOCK_MIN_RR - 1e-9 &&
          s.stop > 0 &&
          s.target > 0 &&
          (s.side === 'long' ? s.stop < s.entry && s.target > s.entry : s.stop > s.entry && s.target < s.entry);
        if (!ok) {
          bad += 1;
          console.log(`  ! ${symbol} ${tf} ${s.strategyId} rr=${s.rr.toFixed(2)} ${s.entry}/${s.stop}/${s.target}`);
        }
      }
    }
  }
  check('주식 분석·채택이 동작한다', analyzed >= 8 && adopted > 0, `분석 ${analyzed} · 채택 ${adopted}`);
  check('주식 시그널 전수 규칙 통과', bad === 0, `${stockSignals}건 · 위반 ${bad}`);

  /* ---------------- 4) 코인 무영향 ---------------- */
  const btc = await fetchCandles('BTCUSDT', '1H', 200);
  const coinA = analyzeSymbol('BTCUSDT', 'BTC', 'crypto', '1H', btc);
  const coinIds = new Set(STRATEGIES.map((s) => s.id));
  check(
    '코인 분석에는 주식 기법이 섞이지 않는다',
    !!coinA &&
      coinIdSafe(coinA.candidates.map((c) => c.id), coinIds) &&
      (coinA.signals ?? []).every((s) => coinIds.has(s.strategyId)),
    coinA ? `후보 ${coinA.candidates.length}종` : '분석 실패',
  );
  check('코인 시그널 손익비는 1.5R 이상', (coinA?.signals ?? []).every((s) => s.rr >= 1.5 - 1e-9), `${coinA?.signals.length ?? 0}건`);

  console.log('');
  console.log(`주식 선물 시그널 검증: ${pass}/${pass + fails.length} 통과`);
  if (fails.length) process.exit(1);
}

function coinIdSafe(list: string[], ids: Set<string>): boolean {
  return list.every((id) => ids.has(id));
}

void main();
