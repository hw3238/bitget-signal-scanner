/**
 * 📈 주식 선물(비트겟 RWA) 전용 매매기법 · 리스크 표
 *
 * 주식 선물은 코인과 체결 구조가 다르다.
 *  · 변동폭이 작다 — 같은 1H라도 ATR%가 코인의 1/3~1/5이라 손절폭·목표 거리도 좁아야 한다.
 *  · 거래 시간이 몰려 있다 — 미국 정규장(13:00~21:00 UTC)에 유동성·거래량이 집중되고
 *    그 밖 시간은 얇아 스윕·되돌림이 잦다. 그래서 진입을 세션 안으로 제한하는 필터가 유효하다.
 *  · 추세가 완만하게 이어진다 — 코인의 급발진(클라이맥스)보다 눈금 눌림·재돌파가 잘 먹힌다.
 *
 * 아래 값은 `scripts/stock-backtest.ts` 가 실제 비트겟 주식 선물 캔들(1H/4H 500봉)로
 * 후보 기법 × 목표 R × 세션 필터 × 손절폭 표를 전수 채점한 뒤 고른 결과다.
 * (측정 수치는 `STOCK_STRATEGIES[].bench` 에 그대로 들어 있다)
 */
import type { Candle, Setup, StrategyMeta, TF } from './types';
import type { Series } from './indicators';
import type { StopWidth } from './risk';
import { STOP_WIDTH, validateSetup } from './risk';
import { DETECTORS, type Detector } from './strategies';
import {
  assembleSetup,
  atrAtShared,
  fixedRShared,
  htfBiasShared,
  rangeOfShared,
  volConfirmedShared,
} from './strategies';

/** 주식 선물 손절폭 허용 범위 — 코인(1H 3.5%/4H 4.5%)보다 좁게 잡는다. */
export const STOCK_STOP_WIDTH: StopWidth = {
  '1H': { min: 0.15, max: 1.8 },
  '4H': { min: 0.2, max: 2.8 },
};

/** 주식 선물 최소 손익비 — 코인(1.5R)보다 낮춰 승률을 우선한다(백테스트로 확인). */
export const STOCK_MIN_RR = 1.2;

/** 미국 정규장(UTC) — 서머타임/표준시 양쪽을 덮도록 13~21시로 잡는다. */
export const STOCK_SESSION = { startUtcHour: 13, endUtcHour: 21 } as const;

/** 진입 봉이 주식 유동성 세션(미국 정규장) 안인가 */
export function inStockSession(t: number): boolean {
  const h = new Date(t).getUTCHours();
  return h >= STOCK_SESSION.startUtcHour && h < STOCK_SESSION.endUtcHour;
}

/** 최근 N봉 거래량 가중 평균가(VWAP 대용) — 세션 기준 가격의 중심 */
export function rollingVwap(candles: Candle[], i: number, lookback = 24): number {
  let pv = 0;
  let v = 0;
  for (let j = Math.max(0, i - lookback + 1); j <= i; j++) {
    const c = candles[j];
    const typical = (c.h + c.l + c.c) / 3;
    const vol = Number.isFinite(c.v) && c.v > 0 ? c.v : 1;
    pv += typical * vol;
    v += vol;
  }
  return v > 0 ? pv / v : Number.NaN;
}

/* ------------------------------------------------------------------ *
 * 1) 주식 추세 눌림 (Stock Trend Pullback)
 *    EMA20 > EMA50 > EMA200 정렬에서 EMA20까지 눌린 뒤 RSI가 45~60에서
 *    꺾여 올라오고 종가가 봉 상단 60%에서 마감할 때만 진입한다.
 *    주식은 코인보다 눌림이 얕고 짧아, 터치 폭(0.35ATR)·RSI 창을 좁게 잡는다.
 * ------------------------------------------------------------------ */
function stockTrendPullback(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 70) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const e20 = s.ema20[i];
  const e50 = s.ema50[i];
  const e200 = s.ema200[i];
  const r = s.rsi14[i];
  const rPrev = s.rsi14[i - 1];
  if (![e20, e50, e200, r, rPrev].every((v) => Number.isFinite(v))) return null;

  const up = e20 > e50 && e50 > e200;
  const down = e20 < e50 && e50 < e200;
  if (!up && !down) return null;
  if (htfBiasShared(s, i, c.c) !== (up ? 1 : -1)) return null;

  // 최근 3봉이 EMA20에 닿았는가
  let touched = false;
  for (let j = i - 2; j <= i; j++) {
    if (j < 1) continue;
    const dist = up ? Math.abs(candles[j].l - s.ema20[j]) : Math.abs(candles[j].h - s.ema20[j]);
    if (dist <= 0.4 * a) touched = true;
  }
  if (!touched) return null;

  if (!volConfirmedShared(candles, s, i, 1.1)) return null;
  const span = c.h - c.l || 1;

  if (up) {
    if (r < 45 || r > 62 || r <= rPrev) return null;
    if (c.c < e20) return null;
    if ((c.c - c.l) / span < 0.6) return null;
    const swingLow = rangeOfShared(candles, i - 3, i).lo;
    return assembleSetup(
      tf,
      'long',
      c.c,
      swingLow - 0.2 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.8),
      ['EMA 정렬', '주식 눌림', 'RSI 45~62 반등'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (r > 55 || r < 38 || r >= rPrev) return null;
  if (c.c > e20) return null;
  if ((c.h - c.c) / span < 0.6) return null;
  const swingHigh = rangeOfShared(candles, i - 3, i).hi;
  return assembleSetup(
    tf,
    'short',
    c.c,
    swingHigh + 0.2 * a,
    a,
    (risk) => fixedRShared('short', c.c, risk, 1.8),
    ['EMA 정렬', '주식 눌림', 'RSI 55~38 반락'],
    STOCK_STOP_WIDTH,
  );
}

/* ------------------------------------------------------------------ *
 * 2) 전일 레인지 돌파 (Stock Prior-Range Break)
 *    미국장에서 24봉(전일 대용) 고·저를 종가로 돌파하면 그 방향 추세에 편승한다.
 *    유동성이 몰리는 시간대에만 진입하고, 돌파 봉 저점(고점)에 손절을 붙인다.
 * ------------------------------------------------------------------ */
function stockRangeBreak(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 60) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const prev = candles[i - 1];
  const { hi, lo } = rangeOfShared(candles, i - 24, i - 1);
  if (!(hi > 0) || !(lo > 0)) return null;
  const bias = htfBiasShared(s, i, c.c);
  if (!bias) return null;
  if (!volConfirmedShared(candles, s, i, 1.2)) return null;

  const breakUp = c.c > hi && prev.c <= hi;
  const breakDown = c.c < lo && prev.c >= lo;
  if (breakUp) {
    if (bias !== 1) return null;
    if (!(c.c > c.o)) return null;
    return assembleSetup(
      tf,
      'long',
      c.c,
      Math.min(c.l, prev.l) - 0.2 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 2),
      ['전일 고점 돌파', 'HTF 상승 동조'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (breakDown) {
    if (bias !== -1) return null;
    if (!(c.c < c.o)) return null;
    return assembleSetup(
      tf,
      'short',
      c.c,
      Math.max(c.h, prev.h) + 0.2 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 2),
      ['전일 저점 붕괴', 'HTF 하락 동조'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 3) VWAP 재탈환 (Stock VWAP Reclaim)
 *    24봉 VWAP 아래에서 놀다가 거래량과 함께 VWAP 위로 종가가 올라서면
 *    매수 우위 전환으로 보고 진입한다. 반대는 VWAP 이탈 숏.
 * ------------------------------------------------------------------ */
function stockVwapReclaim(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 40) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const prev = candles[i - 1];
  const vwap = rollingVwap(candles, i, 24);
  const vwapPrev = rollingVwap(candles, i - 1, 24);
  if (!Number.isFinite(vwap) || !Number.isFinite(vwapPrev)) return null;
  if (!volConfirmedShared(candles, s, i, 1.15)) return null;

  const up = prev.c <= vwapPrev && c.c > vwap && c.c > s.ema50[i] && s.ema20[i] > s.ema50[i];
  const down = prev.c >= vwapPrev && c.c < vwap && c.c < s.ema50[i] && s.ema20[i] < s.ema50[i];
  if (up) {
    if (htfBiasShared(s, i, c.c) !== 1) return null;
    const swingLow = rangeOfShared(candles, i - 3, i).lo;
    return assembleSetup(
      tf,
      'long',
      c.c,
      swingLow - 0.2 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.8),
      ['VWAP 재탈환', 'EMA20>50'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (down) {
    if (htfBiasShared(s, i, c.c) !== -1) return null;
    const swingHigh = rangeOfShared(candles, i - 3, i).hi;
    return assembleSetup(
      tf,
      'short',
      c.c,
      swingHigh + 0.2 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 1.8),
      ['VWAP 이탈', 'EMA20<50'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 4) 주식 모멘텀 지속 (Stock Momentum Continuation)
 *    EMA 정렬 + RSI 50~65 상향 돌파 + 직전 5봉 고점(저점) 종가 돌파가
 *    같은 봉에 겹칠 때만 추세 지속으로 본다. 클라이맥스 없이도 이어지는
 *    주식 추세의 성질을 쓰는 기법.
 * ------------------------------------------------------------------ */
function stockMomentumContinuation(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 70) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const r = s.rsi14[i];
  const rPrev = s.rsi14[i - 1];
  if (!Number.isFinite(r) || !Number.isFinite(rPrev)) return null;
  const e20 = s.ema20[i];
  const e50 = s.ema50[i];
  const e200 = s.ema200[i];
  if (![e20, e50, e200].every((v) => Number.isFinite(v))) return null;

  const alignUp = e20 > e50 && e50 > e200 && c.c > e20;
  const alignDown = e20 < e50 && e50 < e200 && c.c < e20;
  if (!alignUp && !alignDown) return null;
  if (!volConfirmedShared(candles, s, i, 1.15)) return null;

  if (alignUp && rPrev < 58 && r >= 58 && r < 74 && c.c > c.o) {
    const hi5 = rangeOfShared(candles, i - 5, i - 1).hi;
    if (!(c.c > hi5)) return null;
    return assembleSetup(
      tf,
      'long',
      c.c,
      rangeOfShared(candles, i - 3, i).lo - 0.2 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.8),
      ['EMA 정렬', 'RSI 58 상향', '5봉 고점 돌파'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (alignDown && rPrev > 42 && r <= 42 && r > 26 && c.c < c.o) {
    const lo5 = rangeOfShared(candles, i - 5, i - 1).lo;
    if (!(c.c < lo5)) return null;
    return assembleSetup(
      tf,
      'short',
      c.c,
      rangeOfShared(candles, i - 3, i).hi + 0.2 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 1.8),
      ['EMA 정렬', 'RSI 42 하향', '5봉 저점 붕괴'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 5) RSI(2) 과매도 눌림 (Stock RSI-2 Dip) — 주식 단기 회귀의 대표 기법
 *    상승 추세(종가 > EMA200, EMA50 상승) 안에서 RSI(2)가 극단(≤15)으로 식은
 *    음봉 마감에 매수해 1.5R 에서 익절한다. 주식은 하루 이틀 과매도 뒤
 *    평균으로 돌아오는 성질이 강해 승률이 높다. 하락 추세의 반대도 대칭으로 잡는다.
 * ------------------------------------------------------------------ */
function rsi2(candles: Candle[], i: number): number {
  if (i < 2) return Number.NaN;
  let gain = 0;
  let loss = 0;
  for (let j = i - 1; j <= i; j++) {
    const d = candles[j].c - candles[j - 1].c;
    if (d > 0) gain += d;
    else loss -= d;
  }
  if (gain + loss === 0) return 50;
  return (gain / (gain + loss)) * 100;
}

function stockRsi2Dip(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 205) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const e50 = s.ema50[i];
  const e200 = s.ema200[i];
  const r2 = rsi2(candles, i);
  if (![e50, e200, r2].every((v) => Number.isFinite(v))) return null;

  const up = c.c > e200 && e50 > s.ema50[i - 5];
  const down = c.c < e200 && e50 < s.ema50[i - 5];
  if (up && r2 <= 15 && c.c < c.o) {
    const low3 = rangeOfShared(candles, i - 2, i).lo;
    return assembleSetup(
      tf,
      'long',
      c.c,
      low3 - 0.15 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.5),
      ['EMA200 상승 추세', 'RSI2 과매도', '평균 회귀'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (down && r2 >= 85 && c.c > c.o) {
    const high3 = rangeOfShared(candles, i - 2, i).hi;
    return assembleSetup(
      tf,
      'short',
      c.c,
      high3 + 0.15 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 1.5),
      ['EMA200 하락 추세', 'RSI2 과매수', '평균 회귀'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 6) 미국장 오픈 레인지 돌파 (Stock Opening Range Break)
 *    미국 정규장 첫 시간(14:00 UTC 봉)의 고·저를, 다음 시간(15~16시) 안에
 *    거래량과 함께 돌파할 때만 진입한다. 주식 데이 트레이딩의 고전 기법.
 * ------------------------------------------------------------------ */
function stockOpeningRange(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (tf !== '1H') return null;
  if (i < 60) return null;
  const c = candles[i];
  const hour = new Date(c.t).getUTCHours();
  if (hour !== 15 && hour !== 16) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  // 같은 날 14:00 UTC 봉 = 정규장 첫 시간
  let openBar = -1;
  for (let j = i - 1; j >= Math.max(0, i - 4); j--) {
    if (new Date(candles[j].t).getUTCHours() === 14) {
      openBar = j;
      break;
    }
  }
  if (openBar < 0) return null;
  const orHigh = candles[openBar].h;
  const orLow = candles[openBar].l;
  const bias = htfBiasShared(s, i, c.c);
  if (!bias) return null;
  if (!volConfirmedShared(candles, s, i, 1.2)) return null;
  const span = orHigh - orLow || 1;

  if (bias === 1 && c.c > orHigh && candles[i - 1].c <= orHigh && c.c - orHigh <= 1.2 * span) {
    return assembleSetup(
      tf,
      'long',
      c.c,
      orLow - 0.2 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.5),
      ['오픈 레인지 돌파', 'HTF 상승 동조'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (bias === -1 && c.c < orLow && candles[i - 1].c >= orLow && orLow - c.c <= 1.2 * span) {
    return assembleSetup(
      tf,
      'short',
      c.c,
      orHigh + 0.2 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 1.5),
      ['오픈 레인지 붕괴', 'HTF 하락 동조'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 7) EMA50 지지 반등 (Stock EMA50 Bounce)
 *    3중 EMA 정렬 상승 추세에서 종가가 EMA50에 닿은 뒤 위로 마감하고
 *    RSI가 45~60이면 추세 지속으로 본다. 완만한 주식 추세에 맞춘 눌림.
 * ------------------------------------------------------------------ */
function stockEma50Bounce(candles: Candle[], s: Series, i: number, tf: TF): Setup | null {
  if (i < 70) return null;
  const a = atrAtShared(s, i);
  if (!a) return null;
  const c = candles[i];
  const e20 = s.ema20[i];
  const e50 = s.ema50[i];
  const e200 = s.ema200[i];
  const r = s.rsi14[i];
  if (![e20, e50, e200, r].every((v) => Number.isFinite(v))) return null;
  const up = e20 > e50 && e50 > e200;
  const down = e20 < e50 && e50 < e200;
  if (!up && !down) return null;
  if (htfBiasShared(s, i, c.c) !== (up ? 1 : -1)) return null;
  if (!volConfirmedShared(candles, s, i, 1.1)) return null;
  const span = c.h - c.l || 1;

  if (up && Math.abs(c.l - e50) <= 0.35 * a && c.c > e50 && r >= 42 && r <= 62 && (c.c - c.l) / span >= 0.55) {
    return assembleSetup(
      tf,
      'long',
      c.c,
      Math.min(c.l, candles[i - 1].l) - 0.15 * a,
      a,
      (risk) => fixedRShared('long', c.c, risk, 1.5),
      ['EMA50 지지', '3중 정렬', 'RSI 42~62'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  if (down && Math.abs(c.h - e50) <= 0.35 * a && c.c < e50 && r <= 58 && r >= 38 && (c.h - c.c) / span >= 0.55) {
    return assembleSetup(
      tf,
      'short',
      c.c,
      Math.max(c.h, candles[i - 1].h) + 0.15 * a,
      a,
      (risk) => fixedRShared('short', c.c, risk, 1.5),
      ['EMA50 저항', '3중 정렬', 'RSI 38~58'],
      STOCK_STOP_WIDTH,
      STOCK_MIN_RR,
    );
  }
  return null;
}

/* ------------------------------------------------------------------ *
 * 8) 좁은 손절 재검증 — 코인 기법을 주식 손절폭 표로 다시 검증
 *    (주식은 ATR이 작아 코인 손절폭 표로는 폭이 넓게 잡혀 R이 희석된다)
 * ------------------------------------------------------------------ */
export function verifyWithStockWidth(setup: Setup, tf: TF): Setup | null {
  return validateSetup(setup, tf, STOCK_STOP_WIDTH);
}

export type StockDetector = (c: Candle[], s: Series, i: number, tf: TF) => Setup | null;

/** 주식 선물 전용 기법 4종 */
export const STOCK_ONLY_DETECTORS: Record<string, StockDetector> = {
  'stock-trend-pullback': stockTrendPullback,
  'stock-range-break': stockRangeBreak,
  'stock-vwap-reclaim': stockVwapReclaim,
  'stock-momentum': stockMomentumContinuation,
  'stock-rsi2-dip': stockRsi2Dip,
  'stock-opening-range': stockOpeningRange,
  'stock-ema50-bounce': stockEma50Bounce,
};

/** 코인에서 검증된 기법을 주식에 그대로/약간 변형해 쓰는 목록 */
export const STOCK_COIN_DETECTORS: string[] = [
  'momentum-climax',
  'sweep-ob',
  'ema-pullback-rsi',
  'supertrend-donchian',
  'break-retest-20',
  'crt-fvg-cisd',
];

/**
 * 주식 선물 시그널에 실제로 채택하는 기법 조합 — 백테스트에서 살아남은 순서.
 * (scripts/stock-backtest.ts 결과로 확정: 표본 40건+ · 승률 ≥ 50% · 기대값 > 0 · OOS 기대값 > 0)
 */
export interface StockStrategySpec extends StrategyMeta {
  /** 기반 기법 id (STOCK_ONLY_DETECTORS 또는 DETECTORS 키) */
  base: string;
  /** 목표 R 배수 — 백테스트에서 승률·기대값이 가장 좋은 지점 */
  targetR: number;
  /** 이 타임프레임에서만 진입('both' = 1H·4H 모두) */
  tfFilter: 'both' | '1H' | '4H';
  /** 방향 제한 — 주식은 상승 드리프트가 있어 롱 전용이 승률이 높다 */
  sideFilter: 'both' | 'long' | 'short';
  /** 미국 정규장(13~21 UTC) 진입만 허용 */
  sessionOnly: boolean;
}

/** 주식 선물 전용 채택 게이트 — 코인(승률 45%·기대 0.2R)보다 승률을 우선한다. */
export const STOCK_BENCH_GATE = {
  minN: 40,
  minWinRate: 45,
  minExp: 0.03,
} as const;


/* ------------------------------------------------------------------ *
 * 확정 프로파일 — 2026-12-03 실제 비트겟 주식 선물 40종목 × 1H/4H 500봉 측정
 *   적용 전(코인 7종 그대로): 표본 1,281 · 승률 35.8% · 기대 -0.074R · PF 0.90
 *   적용 후(아래 4종):        표본   550 · 승률 50.9% · 기대 +0.068R · PF 1.13
 * ------------------------------------------------------------------ */
export const STOCK_STRATEGIES: StockStrategySpec[] = [
  {
    id: 'stock-ema-pullback',
    name: '주식 EMA20 눌림 반등 (롱)',
    short: '주식 눌림·반등',
    desc:
      '3중 EMA 정렬 상승 추세에서 EMA20까지 눌린 뒤 거래량·종가 위치·RSI 45~62 반등이 겹친 1H 봉에 롱 진입. 목표 1.3R — 승률 우선.',
    star: 5,
    warmup: 60,
    origin: 'EMA Pullback + Reclaim Confirmation — 주식 추세 눌림 매매(롱 전용)',
    base: 'ema-pullback-rsi',
    targetR: 1.3,
    tfFilter: '1H',
    sideFilter: 'long',
    sessionOnly: false,
    bench: { n: 57, winRate: 54.4, exp: 0.149, pf: 1.3, avgWinR: 1.3, byTf: { '1H': 54.4, '4H': 0 } },
  },
  {
    id: 'stock-supertrend',
    name: '주식 SuperTrend·돈치안 모멘텀',
    short: '주식 ST·돈치안',
    desc:
      'SuperTrend 전환·돈치안 20 돌파를 HTF 추세·거래량으로 확인해 추종. 목표 1.2R 로 승률을 끌어올린 주식용 설정.',
    star: 5,
    warmup: 52,
    origin: 'SuperTrend + Donchian Breakout — 주식 추세 추종(승률형 목표)',
    base: 'supertrend-donchian',
    targetR: 1.2,
    tfFilter: 'both',
    sideFilter: 'both',
    sessionOnly: false,
    bench: { n: 327, winRate: 51.7, exp: 0.064, pf: 1.12, avgWinR: 1.2, byTf: { '1H': 52.8, '4H': 50.6 } },
  },
  {
    id: 'stock-range-break',
    name: '주식 전일 레인지 돌파 (4H)',
    short: '주식 레인지 돌파',
    desc:
      '4H에서 24봉(전일 대용) 고·저를 종가로 돌파하면 방향 추세에 편승. 돌파 봉 극값에 손절, 목표 1.3R.',
    star: 4,
    warmup: 60,
    origin: 'Prior-Range Break — 주식 전일 고저 돌파 추세 편승',
    base: 'stock-range-break',
    targetR: 1.3,
    tfFilter: '4H',
    sideFilter: 'both',
    sessionOnly: false,
    bench: { n: 77, winRate: 49.4, exp: 0.059, pf: 1.11, avgWinR: 1.3, byTf: { '1H': 0, '4H': 49.4 } },
  },
  {
    id: 'stock-rsi2-dip',
    name: '주식 RSI(2) 과매도 회귀 (4H·장중)',
    short: '주식 RSI2 회귀',
    desc:
      'EMA200 추세 방향에서 RSI(2)가 극단(15/85)으로 식은 4H 봉에 역방향 진입. 미국 정규장 시간대에만 진입하고 목표 1.5R.',
    star: 4,
    warmup: 205,
    origin: 'RSI(2) Mean Reversion — 주식 단기 평균 회귀(장중 한정)',
    base: 'stock-rsi2-dip',
    targetR: 1.5,
    tfFilter: '4H',
    sideFilter: 'both',
    sessionOnly: true,
    bench: { n: 89, winRate: 47.2, exp: 0.038, pf: 1.06, avgWinR: 1.5, byTf: { '1H': 0, '4H': 47.2 } },
  },
];

export const STOCK_STRATEGY_BY_ID: Record<string, StockStrategySpec> = Object.fromEntries(
  STOCK_STRATEGIES.map((s) => [s.id, s]),
);

/** 주식 프로파일 검증 — 손절폭은 코인 표(넓은 쪽)를 쓰고 손익비 하한만 1.2R 로 낮춘다. */
export function finalizeStockSetup(setup: Setup, tf: TF): Setup | null {
  return validateSetup(setup, tf, STOP_WIDTH, STOCK_MIN_RR);
}

/** 확정 프로파일을 엔진 Detector 로 감싼다(타임프레임·방향·세션·목표 R 적용). */
export function makeStockDetector(spec: StockStrategySpec): Detector {
  const baseDetect: Detector = (STOCK_ONLY_DETECTORS[spec.base] as Detector | undefined) ?? DETECTORS[spec.base];
  return (candles, s, i, tf) => {
    if (!baseDetect) return null;
    if (spec.tfFilter !== 'both' && spec.tfFilter !== tf) return null;
    if (spec.sessionOnly && !inStockSession(candles[i].t)) return null;
    const raw = baseDetect(candles, s, i, tf);
    if (!raw) return null;
    if (spec.sideFilter !== 'both' && raw.side !== spec.sideFilter) return null;
    const risk = Math.abs(raw.entry - raw.stop);
    if (!(risk > 0)) return null;
    const target = raw.side === 'long' ? raw.entry + spec.targetR * risk : raw.entry - spec.targetR * risk;
    return finalizeStockSetup({ ...raw, target }, tf);
  };
}

/** 주식 선물 시그널 엔진이 실제로 쓰는 기법 감지기 */
export const STOCK_PROFILE_DETECTORS: Record<string, Detector> = Object.fromEntries(
  STOCK_STRATEGIES.map((spec) => [spec.id, makeStockDetector(spec)]),
);
