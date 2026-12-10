/**
 * ⚡ Bitget v2 공개 API 어댑터 (COTA 비트겟 인텔리전스)
 *
 *  · OKX 판(v1.1.x)의 인텔리전스 화면(롱숏·펀딩·오더북·스파이크·히트맵·백테스트·고점 숏)을
 *    **비트겟 v2 USDT-M 선물** 그대로 옮기기 위한 데이터 계층이다.
 *  · 심볼 표기는 COTA 내부 표기(`BTCUSDT`)와 같다 — OKX 의 `BTC-USDT-SWAP` 같은 변환이 없다.
 *    (`toInstId`/`toSymbol` 은 옛 코드 호환을 위해 남겨 두었고 비트겟에서는 항등 변환이다)
 *  · 캔들 응답은 **최신 봉이 0번**이라 반드시 시간 오름차순으로 뒤집는다.
 *    `candles` 상한 300봉을 넘으면 `history-candles`(endTime=가장 오래된 봉)로 이어 받아 합친다.
 *  · 계약 스펙(호가 단위·수량 단위·최대 배율)은 10분 캐시 — 주문 수량·호가 변환의 기준이다.
 *  · 모든 요청은 전역 요청 게이트(`requestGate`)를 지나 비트겟 공개 한도를 지킨다.
 *  · 롱숏 계좌/포지션 비율·테이커 대금은 비트겟이 **공개 엔드포인트로** 제공하고 CORS 도 열려 있다
 *    (`access-control-allow-origin: *`) → 화면·웹 모두 원본 통계를 그대로 쓴다(추정치 아님).
 *    테이커 대금·OI 추이는 비트겟 공개 API 가 시계열을 주지 않아 최근 체결(`fills`)과
 *    티커 스냅숏으로 대신한다.
 */
import type { Candle, Contract, TF, Ticker } from '../engine/types';
import { isFxSymbol, isStockSymbol } from '../engine/universe';
import { requestGate, sleep } from './rateLimiter';

const BASE = 'https://api.bitget.com';
const PRODUCT = 'USDT-FUTURES';
const TF_BAR: Record<TF, BitgetBar> = { '1H': '1H', '4H': '4H' };

/** 비트겟 캔들 granularity 값 — 대소문자를 구분한다(`5m`, `15m`, `1H`, `4H`). */
export type BitgetBar = '1m' | '5m' | '15m' | '1H' | '4H' | '1D';

/** bar 길이(ms) — 부분 봉 거래량을 시간 비율로 보정할 때 쓴다. */
export const BAR_MS: Record<BitgetBar, number> = {
  '1m': 60_000,
  '5m': 5 * 60_000,
  '15m': 15 * 60_000,
  '1H': 3_600_000,
  '4H': 4 * 3_600_000,
  '1D': 24 * 3_600_000,
};

/** 비트겟 v2 응답 봉투 */
interface BitgetEnvelope<T> {
  code: string;
  msg: string;
  requestTime?: number;
  data: T;
}

/* ------------------------------------------------------------------ *
 * 심볼 변환 — 비트겟은 COTA 표기와 같다(호환용 함수)
 * ------------------------------------------------------------------ */

/** COTA 심볼(`BTCUSDT`) → 비트겟 심볼(`BTCUSDT`) */
export function toInstId(symbol: string): string {
  return String(symbol || '').trim().toUpperCase();
}

/** 비트겟 심볼(`BTCUSDT`) → COTA 심볼(`BTCUSDT`) */
export function toSymbol(symbol: string): string {
  return String(symbol || '').trim().toUpperCase();
}

/** 기반자산(`BTC`·`1INCH`) — 롱숏 통계 키 */
export function ccyOf(symbol: string): string {
  return String(symbol || '').toUpperCase().replace(/USDT$/, '');
}

/* ------------------------------------------------------------------ *
 * 요청
 * ------------------------------------------------------------------ */

const isRateLimit = (code: string, msg: string): boolean =>
  code === '429' || code === '40034' || /too many requests|rate limit/i.test(msg || '');

async function getJson<T>(path: string, attempt = 0): Promise<T> {
  await requestGate.acquire();
  let res: Response;
  try {
    res = await fetch(`${BASE}${path}`, { headers: { accept: 'application/json' } });
  } catch (err) {
    requestGate.release();
    if (attempt < 2) {
      await sleep(320 * (attempt + 1));
      return getJson<T>(path, attempt + 1);
    }
    throw err;
  }
  requestGate.release();

  if (res.status === 429) {
    const retryAfter = Number(res.headers.get('retry-after'));
    requestGate.onThrottle(Number.isFinite(retryAfter) ? retryAfter * 1000 : 0);
    if (attempt < 4) {
      await sleep(Math.min(2600, 320 * (attempt + 1)) + Math.random() * 160);
      return getJson<T>(path, attempt + 1);
    }
    throw new Error('요청 한도 초과(429)');
  }
  if (!res.ok) {
    if (attempt < 2 && res.status >= 500) {
      await sleep(300 * (attempt + 1));
      return getJson<T>(path, attempt + 1);
    }
    throw new Error(`HTTP ${res.status}`);
  }

  const body = (await res.json()) as BitgetEnvelope<T>;
  if (body.code !== '00000') {
    if (isRateLimit(String(body.code), String(body.msg ?? ''))) {
      requestGate.onThrottle();
      if (attempt < 4) {
        await sleep(Math.min(2600, 320 * (attempt + 1)) + Math.random() * 160);
        return getJson<T>(path, attempt + 1);
      }
    }
    throw new Error(body.msg || `code ${body.code}`);
  }
  requestGate.onSuccess();
  return body.data;
}

/** 여러 비동기 작업을 동시 수 제한으로 실행한다(거래소 요청 한도 보호). */
async function mapLimit<T, R>(items: T[], limit: number, fn: (item: T, index: number) => Promise<R>): Promise<R[]> {
  const out = new Array<R>(items.length);
  let cursor = 0;
  const workers = Array.from({ length: Math.max(1, Math.min(limit, items.length)) }, async () => {
    for (;;) {
      const i = cursor++;
      if (i >= items.length) return;
      out[i] = await fn(items[i], i);
    }
  });
  await Promise.all(workers);
  return out;
}

/* ------------------------------------------------------------------ *
 * 계약 스펙 (10분 캐시)
 * ------------------------------------------------------------------ */

export interface BitgetSpec {
  symbol: string;
  base: string;
  /** 수량 최소 단위(코인) — 비트겟은 계약이 아니라 코인 수량으로 주문한다 */
  minTradeNum: number;
  /** 수량 소수 자리 */
  volumePlace: number;
  /** 수량 배수(sizeMultiplier) — 1 이면 코인 수량 그대로 */
  sizeMultiplier: number;
  /** 최소 주문 금액(USDT) */
  minTradeUsdt: number;
  /** 최대 레버리지 */
  maxLever: number;
  /** 소수 자리수 — pricePlace */
  priceDecimals: number;
  /** 최소 호가 = priceEndStep × 10^-priceDecimals (Bitget priceEndStep 과 같은 의미) */
  priceStep: number;
  /** 최소 호가 원값 */
  tickSize: number;
}

interface ContractsCache {
  at: number;
  list: BitgetSpec[];
  bySymbol: Map<string, BitgetSpec>;
}

let contractsCache: ContractsCache | null = null;
const CONTRACTS_TTL_MS = 10 * 60_000;

async function loadContracts(): Promise<ContractsCache> {
  const now = Date.now();
  if (contractsCache && now - contractsCache.at < CONTRACTS_TTL_MS) return contractsCache;
  const raw = await getJson<Array<Record<string, unknown>>>(
    `/api/v2/mix/market/contracts?productType=${PRODUCT}`,
  );
  const list: BitgetSpec[] = [];
  for (const row of raw) {
    if (String(row.symbolStatus ?? 'normal') !== 'normal') continue;
    const symbol = String(row.symbol ?? '').toUpperCase();
    if (!symbol.endsWith('USDT')) continue;
    // 주식 선물(RWA)·FX·금·지수는 코인 화면 대상이 아니다 — 계약·티커·통계 전부에서 제외.
    if (row.isRwa === 'YES') continue;
    if (isFxSymbol(symbol) || isStockSymbol(symbol)) continue;
    const priceDecimals = Number(row.pricePlace);
    const priceStep = Number(row.priceEndStep);
    const minTradeNum = Number(row.minTradeNum);
    if (!Number.isFinite(priceDecimals) || !Number.isFinite(priceStep) || !(priceStep > 0)) continue;
    list.push({
      symbol,
      base: String(row.baseCoin ?? symbol.replace(/USDT$/, '')),
      minTradeNum: Number.isFinite(minTradeNum) && minTradeNum > 0 ? minTradeNum : 0,
      volumePlace: Number(row.volumePlace) || 0,
      sizeMultiplier: Number(row.sizeMultiplier) > 0 ? Number(row.sizeMultiplier) : 1,
      minTradeUsdt: Number(row.minTradeUSDT) > 0 ? Number(row.minTradeUSDT) : 0,
      maxLever: Number(row.maxLever) > 0 ? Math.round(Number(row.maxLever)) : 0,
      priceDecimals: Math.max(0, Math.min(8, priceDecimals)),
      priceStep: Math.round(priceStep) > 0 ? Math.round(priceStep) : 1,
      tickSize: priceStep * 10 ** -priceDecimals,
    });
  }
  const bySymbol = new Map(list.map((s) => [s.symbol, s]));
  contractsCache = { at: now, list, bySymbol };
  return contractsCache;
}

/** 계약 스펙 — 캐시된 목록에서 찾는다(없으면 null). */
export async function contractSpec(symbol: string): Promise<BitgetSpec | null> {
  const cache = await loadContracts();
  return cache.bySymbol.get(toSymbol(symbol)) ?? null;
}

/* ------------------------------------------------------------------ *
 * 계약 목록
 * ------------------------------------------------------------------ */

export async function fetchContracts(): Promise<Contract[]> {
  const cache = await loadContracts();
  return cache.list.map((s) => ({
    symbol: s.symbol,
    base: s.base,
    asset: 'crypto' as const,
    isRwa: false,
    decimals: s.priceDecimals,
    priceEndStep: s.priceStep,
    minTradeNum: s.minTradeNum > 0 ? s.minTradeNum : undefined,
    volumePlace: s.volumePlace,
    // 비트겟은 코인 수량 단위로 주문한다 — 배수는 계약 스펙값 그대로 넘긴다.
    sizeMultiplier: s.sizeMultiplier,
    minTradeUsdt: s.minTradeUsdt > 0 ? s.minTradeUsdt : undefined,
    maxLever: s.maxLever > 0 ? s.maxLever : undefined,
  })).sort((a, b) => a.symbol.localeCompare(b.symbol));
}

/* ------------------------------------------------------------------ *
 * 펀딩비 (심볼 단위 · 3분 캐시)
 * ------------------------------------------------------------------ */

export interface FundingInfo {
  /** 해당 정산 주기의 펀딩비(%) — 8시간 기준으로 환산하지 않은 원값 */
  rate: number;
  /** 정산 주기(시간) — 비트겟은 대부분 8시간 */
  interval: number;
  /** 다음 정산 시각(ms) */
  nextUpdate: number;
  /** 다음 정산까지 남은 ms */
  remaining: number;
}

interface RawFunding {
  symbol: string;
  fundingRate: string;
  fundingRateInterval: string;
  nextUpdate: string;
}

const fundingCache = new Map<string, { at: number; info: FundingInfo }>();
const FUNDING_TTL_MS = 3 * 60_000;

function fundingInfoOf(row: RawFunding): FundingInfo | null {
  const raw = Number(row.fundingRate);
  if (!Number.isFinite(raw)) return null;
  const hours = Number(row.fundingRateInterval);
  const next = Number(row.nextUpdate) || 0;
  return {
    rate: raw * 100,
    // 정산 주기는 거래소가 주는 값 그대로 쓴다(연환산을 화면에서 중복 곱하지 않게).
    interval: hours >= 1 && hours <= 24 ? hours : 8,
    nextUpdate: next,
    remaining: next > 0 ? Math.max(0, next - Date.now()) : 0,
  };
}

export async function fetchFundingOne(symbol: string, force = false): Promise<FundingInfo | null> {
  const key = toSymbol(symbol);
  const cached = fundingCache.get(key);
  if (!force && cached && Date.now() - cached.at < FUNDING_TTL_MS) return cached.info;
  try {
    const rows = await getJson<RawFunding[]>(
      `/api/v2/mix/market/current-fund-rate?productType=${PRODUCT}&symbol=${encodeURIComponent(key)}`,
    );
    const row = rows && rows[0];
    if (!row) return cached?.info ?? null;
    const info = fundingInfoOf(row);
    if (!info) return cached?.info ?? null;
    fundingCache.set(key, { at: Date.now(), info });
    return info;
  } catch {
    return cached?.info ?? null;
  }
}

/**
 * 여러 종목 펀딩 한꺼번에 — 비트겟은 `symbol` 없이 부르면 **전 종목**을 한 번에 준다.
 *  · 한 번의 호출로 표·레이더 전체를 채우고, 실패하면 종목별 조회로 물러난다.
 */
export async function fetchFundingBoard(symbols: string[], limit = 100): Promise<Map<string, FundingInfo>> {
  const targets = [...new Set(symbols.map(toSymbol))];
  const want = new Set(targets.slice(0, limit));
  const map = new Map<string, FundingInfo>();
  try {
    const rows = await getJson<RawFunding[]>(`/api/v2/mix/market/current-fund-rate?productType=${PRODUCT}`);
    if (Array.isArray(rows) && rows.length) {
      for (const row of rows) {
        const symbol = toSymbol(row.symbol);
        if (!want.has(symbol)) continue;
        const info = fundingInfoOf(row);
        if (!info) continue;
        fundingCache.set(symbol, { at: Date.now(), info });
        map.set(symbol, info);
      }
      if (map.size) return map;
    }
  } catch {
    /* 전 종목 조회 실패 — 종목별로 물러난다 */
  }
  const rows = await mapLimit([...want], 6, async (symbol) => [symbol, await fetchFundingOne(symbol)] as const);
  for (const [symbol, info] of rows) if (info) map.set(symbol, info);
  return map;
}

/* ------------------------------------------------------------------ *
 * 티커 · 미결제약정
 * ------------------------------------------------------------------ */

interface OiCache {
  at: number;
  bySymbol: Map<string, number>;
}
let oiCache: OiCache | null = null;
const OI_TTL_MS = 45_000;

interface RawTicker {
  symbol: string;
  lastPr: string;
  high24h?: string;
  low24h?: string;
  change24h?: string;
  quoteVolume?: string;
  usdtVolume?: string;
  fundingRate?: string;
  holdingAmount?: string;
  openUtc?: string;
}

async function loadTickerRows(): Promise<RawTicker[]> {
  return getJson<RawTicker[]>(`/api/v2/mix/market/tickers?productType=${PRODUCT}`);
}

/**
 * 전체 USDT-M 미결제약정 — 티커의 `holdingAmount`(기초자산 수량)를 그대로 쓴다.
 *  · `force` 면 캐시를 건너뛴다(스파이크 레이더의 OI 변화 측정용 — 45초 캐시면 변화가 0으로 보인다).
 */
export async function fetchOpenInterestBoard(force = false): Promise<Map<string, number>> {
  if (!force && oiCache && Date.now() - oiCache.at < OI_TTL_MS) return oiCache.bySymbol;
  const specs = await loadContracts();
  const rows = await loadTickerRows();
  const bySymbol = new Map<string, number>();
  for (const row of rows) {
    const symbol = toSymbol(row.symbol);
    if (!specs.bySymbol.has(symbol)) continue;
    const oi = Number(row.holdingAmount);
    if (oi > 0) bySymbol.set(symbol, oi);
  }
  oiCache = { at: Date.now(), bySymbol };
  return bySymbol;
}

export async function fetchOpenInterest(symbol: string): Promise<number> {
  const board = await fetchOpenInterestBoard();
  return board.get(toSymbol(symbol)) ?? 0;
}

export async function fetchTickers(): Promise<Ticker[]> {
  const [raw, specs, oi] = await Promise.all([
    loadTickerRows(),
    loadContracts(),
    fetchOpenInterestBoard().catch(() => new Map<string, number>()),
  ]);
  const tickers: Ticker[] = [];
  for (const t of raw) {
    const symbol = toSymbol(t.symbol);
    const spec = specs.bySymbol.get(symbol);
    if (!spec) continue;
    const last = Number(t.lastPr);
    if (!(last > 0)) continue;
    const open = Number(t.openUtc);
    const change = Number(t.change24h);
    tickers.push({
      symbol,
      last,
      change24h: Number.isFinite(change) && change !== 0 ? change * 100 : open > 0 ? ((last - open) / open) * 100 : 0,
      quoteVolume: Number(t.usdtVolume ?? t.quoteVolume) || 0,
      // 티커의 펀딩은 '지금 정산 주기'의 값 — 8시간 환산은 enrichFunding 이 맡는다.
      fundingRate: Number(t.fundingRate ?? 0) * 100,
      high24h: Number(t.high24h) || last,
      low24h: Number(t.low24h) || last,
      openInterestBase: oi.get(symbol),
    });
  }
  return tickers;
}

/**
 * 티커에 펀딩비를 채운다(8시간 환산 %).
 *  · 표·시그널·생존 성적표가 모두 `Ticker.fundingRate` 를 8시간 기준으로 읽는다.
 *  · 거래대금 상위만 채워 호출 수를 묶는다(기본 100종목).
 */
export async function enrichFunding(tickers: Ticker[], limit = 100): Promise<Ticker[]> {
  if (tickers.length === 0) return tickers;
  const ranked = [...tickers].sort((a, b) => b.quoteVolume - a.quoteVolume).slice(0, limit);
  const board = await fetchFundingBoard(ranked.map((t) => t.symbol), limit);
  if (board.size === 0) return tickers;
  return tickers.map((t) => {
    const info = board.get(t.symbol);
    if (!info) return t;
    return { ...t, fundingRate: info.rate * (8 / (info.interval || 8)) };
  });
}

/* ------------------------------------------------------------------ *
 * 캔들
 * ------------------------------------------------------------------ */

const CANDLE_MAX = 300;

/**
 * 캔들 — 비트겟은 최신 봉이 0번이므로 뒤집어 오름차순으로 돌려준다.
 *  · `bar` 는 대소문자를 구분한다(`1H`, `4H`) — 소문자로 보내면 40011 오류.
 */
export async function fetchCandles(symbol: string, tf: TF, limit = 200): Promise<Candle[]> {
  return fetchCandlesBar(symbol, TF_BAR[tf] ?? '1H', limit);
}

/**
 * bar 지정 캔들 — 5m/15m 스파이크 · 1H/4H 백테스트가 같은 페이지네이션·정렬 규칙을 쓴다.
 *  · `candles` 는 최대 300봉 · 그보다 과거는 `history-candles`(endTime)로 이어 받는다.
 *  · `closedOnly` 면 아직 닫히지 않은 봉(ts + barMs > now)을 버린다(전략 탐지·백테스트용).
 */
export async function fetchCandlesBar(
  symbol: string,
  bar: BitgetBar,
  limit = 200,
  options: { closedOnly?: boolean } = {},
): Promise<Candle[]> {
  const want = Math.max(20, Math.min(1000, Math.round(limit)));
  const sym = toSymbol(symbol);
  const barMs = BAR_MS[bar];
  const out: Candle[] = [];
  let endTime: number | null = null;
  for (let page = 0; page < 5 && out.length < want; page += 1) {
    const take = Math.min(CANDLE_MAX, want - out.length);
    const path =
      (page === 0 ? '/api/v2/mix/market/candles' : '/api/v2/mix/market/history-candles') +
      `?symbol=${encodeURIComponent(sym)}&productType=${PRODUCT}&granularity=${bar}&limit=${take}` +
      (endTime ? `&endTime=${endTime}` : '');
    const rows = await getJson<string[][]>(path).catch(() => [] as string[][]);
    if (!rows.length) break;
    const parsed = rows.map((row) => ({
      t: Number(row[0]),
      o: Number(row[1]),
      h: Number(row[2]),
      l: Number(row[3]),
      c: Number(row[4]),
      // 비트겟 [ts, o, h, l, c, 기초자산 거래량, USDT 거래량] — 거래량 비율 지표는 기초자산 수량을 쓴다.
      v: Number(row[5]),
    }));
    const valid = parsed.filter((c) => c.t > 0 && c.c > 0);
    if (!valid.length) break;
    out.push(...valid);
    const oldest = Math.min(...valid.map((c) => c.t));
    // 다음 페이지는 이번 페이지의 가장 오래된 봉 **이전**을 요청한다.
    endTime = oldest - barMs;
    if (rows.length < take) break;
  }
  const byTime = new Map<number, Candle>();
  for (const c of out) {
    if (!(c.t > 0) || !(c.c > 0)) continue;
    byTime.set(c.t, c);
  }
  const now = Date.now();
  const sorted = [...byTime.values()].sort((a, b) => a.t - b.t);
  const closed = options.closedOnly ? sorted.filter((c) => c.t + barMs <= now) : sorted;
  return closed.slice(-want);
}

/* ------------------------------------------------------------------ *
 * 롱/숏 비율 · 테이커 대금 · OI 추이
 * ------------------------------------------------------------------ */

export type StatPeriod = '5m' | '15m' | '1H' | '4H' | '1D';

export interface RatioPoint {
  /** epoch ms */
  at: number;
  /** 롱/숏 비율 (1.0 = 균형, 2.0 = 롱이 2배) */
  ratio: number;
}

interface RawRatio {
  ts: string;
  longAccountRatio?: string;
  shortAccountRatio?: string;
  longShortAccountRatio?: string;
  longPositionRatio?: string;
  shortPositionRatio?: string;
  longShortPositionRatio?: string;
}

/**
 * 롱숏 통계 캐시(90초) — 레이더·카드 배지가 같은 종목을 반복 조회해 429 를 만들지 않게 한다.
 *  · 실패는 캐시하지 않는다(다음 조회에서 다시 시도).
 */
const ratioCache = new Map<string, { at: number; points: RatioPoint[] }>();
const RATIO_TTL_MS = 90_000;

async function ratioSeries(
  kind: 'account-long-short' | 'position-long-short',
  field: 'longShortAccountRatio' | 'longShortPositionRatio',
  ccy: string,
  period: StatPeriod,
  limit: number,
): Promise<RatioPoint[]> {
  const symbol = `${ccy}USDT`;
  const key = `${kind}:${symbol}:${period}`;
  const hit = ratioCache.get(key);
  if (hit && Date.now() - hit.at < RATIO_TTL_MS) return hit.points.slice(-limit);
  try {
    const rows = await getJson<RawRatio[]>(
      `/api/v2/mix/market/${kind}?symbol=${encodeURIComponent(symbol)}&productType=${PRODUCT}&period=${period}`,
    );
    const points = rows
      .map((row) => ({ at: Number(row.ts), ratio: Number(row[field]) }))
      .filter((p) => Number.isFinite(p.at) && Number.isFinite(p.ratio) && p.ratio > 0)
      .sort((a, b) => a.at - b.at);
    if (points.length) ratioCache.set(key, { at: Date.now(), points });
    return points.slice(-limit);
  } catch {
    // 일시적 429·미제공 종목 — 빈 배열(화면은 '추정' 표기로 정직하게 대체한다).
    return [];
  }
}

/** 롱/숏 계좌수 비율 — 계정 기준(개인 심리) */
export async function fetchLongShortAccountRatio(ccy: string, period: StatPeriod = '1H', limit = 24): Promise<RatioPoint[]> {
  return ratioSeries('account-long-short', 'longShortAccountRatio', ccy, period, limit);
}

/** 롱/숏 포지션 비율 — 포지션 규모 기준(고래 심리) */
export async function fetchLongShortPositionRatio(ccy: string, period: StatPeriod = '1H', limit = 24): Promise<RatioPoint[]> {
  return ratioSeries('position-long-short', 'longShortPositionRatio', ccy, period, limit);
}

export interface TakerPoint {
  at: number;
  /** 테이커 매도대금(USDT) */
  sell: number;
  /** 테이커 매수대금(USDT) */
  buy: number;
  /** (buy-sell)/(buy+sell) — +면 매수 우위 */
  delta: number;
}

/**
 * 테이커 매수/매도 대금 — 비트겟 공개 API 는 시계열을 주지 않는다.
 *  · 최근 체결(`fills`, 최대 100건)을 방향별로 합산한 **한 점**을 돌려준다(단기 공격 방향).
 *  · 시계열이 필요한 화면은 `takerDeltaFromTrades` 로 델타만 쓴다.
 */
export async function fetchTakerVolume(ccy: string, _period: StatPeriod = '1H', _limit = 24): Promise<TakerPoint[]> {
  try {
    const trades = await fetchRecentTrades(`${ccy}USDT`, 100);
    if (!trades.length) return [];
    let buy = 0;
    let sell = 0;
    for (const t of trades) {
      if (t.side === 'buy') buy += t.usd;
      else sell += t.usd;
    }
    const total = buy + sell;
    if (!(total > 0)) return [];
    return [{ at: trades[trades.length - 1].at, sell, buy, delta: (buy - sell) / total }];
  } catch {
    return [];
  }
}

export interface OiPoint {
  at: number;
  /** 계약(USDT) 기준 미결제약정 */
  oiUsd: number;
  /** 거래량(USDT) */
  volUsd: number;
}

/**
 * OI·거래량 추이 — 비트겟 공개 API 는 OI 시계열을 주지 않는다.
 *  · 앱이 쌓아 둔 OI 스냅숏(`lib/oiSnapshot`)이 있으므로 여기서는 빈 배열을 돌려준다(가짜 값 금지).
 */
export async function fetchOiHistory(_ccy: string, _period: StatPeriod = '1H', _limit = 24): Promise<OiPoint[]> {
  return [];
}

/* ------------------------------------------------------------------ *
 * 오더북 · 최근 체결
 * ------------------------------------------------------------------ */

export interface BookLevel {
  price: number;
  /** 기초자산 수량(코인) */
  size: number;
  /** USDT 금액 */
  usd: number;
}

export interface OrderBook {
  at: number;
  bids: BookLevel[];
  asks: BookLevel[];
}

/** 오더북 — 비트겟 `merge-depth` 는 이미 코인 수량으로 준다. */
export async function fetchOrderBook(symbol: string, depth = 50): Promise<OrderBook> {
  const body = await getJson<{ asks?: Array<[number, number]>; bids?: Array<[number, number]>; ts?: string }>(
    `/api/v2/mix/market/merge-depth?symbol=${encodeURIComponent(toSymbol(symbol))}&productType=${PRODUCT}&limit=${Math.max(1, Math.min(100, depth))}`,
  );
  const parse = (levels: Array<[number, number]> | undefined): BookLevel[] =>
    (levels ?? []).map(([price, size]) => ({ price, size, usd: price * size }));
  return {
    at: Number(body?.ts) || Date.now(),
    bids: parse(body?.bids),
    asks: parse(body?.asks),
  };
}

export interface BitgetTrade {
  id: string;
  symbol: string;
  price: number;
  /** 기초자산 수량(코인) */
  size: number;
  usd: number;
  at: number;
  side: 'buy' | 'sell';
}

/** 최근 체결 — `fills` 는 최대 100건이다. */
export async function fetchRecentTrades(symbol: string, limit = 100): Promise<BitgetTrade[]> {
  const sym = toSymbol(symbol);
  const rows = await getJson<Array<Record<string, string>>>(
    `/api/v2/mix/market/fills?symbol=${encodeURIComponent(sym)}&productType=${PRODUCT}&limit=${Math.max(1, Math.min(100, limit))}`,
  );
  return rows
    .map((row) => {
      const price = Number(row.price);
      const size = Number(row.size);
      return {
        id: `bitget:${row.tradeId ?? `${sym}:${row.ts}:${row.price}`}`,
        symbol: sym,
        price,
        size,
        usd: price * size,
        at: Number(row.ts),
        side: row.side === 'sell' ? ('sell' as const) : ('buy' as const),
      };
    })
    .filter((t) => t.price > 0 && t.size > 0)
    .sort((a, b) => a.at - b.at);
}

/* ------------------------------------------------------------------ *
 * WebSocket — 실시간 체결·호가·티커
 * ------------------------------------------------------------------ */

export const BITGET_WS_PUBLIC = 'wss://ws.bitget.com/v2/ws/public';
/** 비트겟 공식 공개 스트림 — 한 경로만 제공한다(끊기면 지수 백오프로 재연결). */
export const WS_ENDPOINTS = [BITGET_WS_PUBLIC];

/** COTA 내부 채널 이름 — 화면 코드가 거래소 이름을 모르게 한다. */
export type BitgetWsChannel = 'trades' | 'books5' | 'tickers';

export interface BitgetWsMessage {
  channel: BitgetWsChannel;
  instId: string;
  data: Array<Record<string, unknown>>;
}

export interface BitgetWsHandle {
  stop: () => void;
}

/** 비트겟 채널 이름 → 내부 이름 */
const CHANNEL_IN: Record<BitgetWsChannel, string> = {
  trades: 'trade',
  books5: 'books5',
  tickers: 'ticker',
};

/**
 * 구독 — 한 연결에 채널을 묶어 보낸다. 비트겟은 30초마다 'ping' 문자열을 보내야 유지된다.
 *  · 메시지 `arg.instId` 는 비트겟 심볼(`BTCUSDT`) 그대로다.
 */
export function subscribeBitget(
  channels: Array<{ channel: BitgetWsChannel; instId: string }>,
  onMessage: (msg: BitgetWsMessage) => void,
  onStatus?: (state: 'open' | 'closed' | 'error') => void,
): BitgetWsHandle {
  let socket: WebSocket | null = null;
  let stopped = false;
  let ping: ReturnType<typeof setInterval> | null = null;
  let retry = 0;

  const connect = () => {
    if (stopped) return;
    try {
      socket = new WebSocket(WS_ENDPOINTS[0]);
    } catch {
      return;
    }
    socket.onopen = () => {
      retry = 0;
      onStatus?.('open');
      socket?.send(
        JSON.stringify({
          op: 'subscribe',
          args: channels.map((c) => ({
            instType: PRODUCT,
            channel: CHANNEL_IN[c.channel],
            instId: toInstId(c.instId),
          })),
        }),
      );
      ping = setInterval(() => {
        try {
          socket?.send('ping');
        } catch {
          /* 닫히는 중 */
        }
      }, 25000);
    };
    socket.onmessage = (event) => {
      if (typeof event.data !== 'string' || event.data === 'pong') return;
      let msg: {
        arg?: { channel?: string; instId?: string };
        data?: Array<Record<string, unknown>>;
        event?: string;
      };
      try {
        msg = JSON.parse(event.data);
      } catch {
        return; // 'pong'
      }
      const channel = msg.arg?.channel;
      if (!channel || !msg.data) return;
      const mapped: BitgetWsChannel | null =
        channel === 'trade' ? 'trades' : channel === 'books5' ? 'books5' : channel === 'ticker' ? 'tickers' : null;
      if (!mapped) return;
      onMessage({ channel: mapped, instId: msg.arg?.instId ?? '', data: msg.data });
    };
    socket.onerror = () => onStatus?.('error');
    socket.onclose = () => {
      if (ping) clearInterval(ping);
      ping = null;
      if (stopped) return;
      onStatus?.('closed');
      retry += 1;
      setTimeout(connect, Math.min(15000, 1000 * 2 ** Math.min(4, retry)));
    };
  };

  connect();
  return {
    stop: () => {
      stopped = true;
      if (ping) clearInterval(ping);
      ping = null;
      try {
        socket?.close();
      } catch {
        /* 이미 닫힘 */
      }
      socket = null;
    },
  };
}

/* ------------------------------------------------------------------ *
 * 최근 체결 기반 심리 보조 지표
 * ------------------------------------------------------------------ */

/**
 * 최근 체결에서 테이커 매수/매도 델타(-1~1)를 계산한다.
 *  · 100건 한도라 **단기(수 분) 공격 방향**만 반영한다 — 24시간 통계가 아니다.
 */
export async function takerDeltaFromTrades(symbol: string): Promise<number> {
  const trades = await fetchRecentTrades(symbol, 100);
  let buy = 0;
  let sell = 0;
  for (const t of trades) {
    if (t.side === 'buy') buy += t.usd;
    else sell += t.usd;
  }
  const total = buy + sell;
  return total > 0 ? (buy - sell) / total : 0;
}

/**
 * 롱 비중(%) 추정 — 롱숏 통계를 못 읽는 환경(옛 APK·차단망)에서 쓰는 대체값.
 *  · 펀딩(양수 = 롱 과열) · 24h 가격 추세 · 테이커 공격 방향을 가중 합산한다.
 *  · 결과는 15~85% 로 제한해 '확정 통계'처럼 보이지 않게 한다(화면은 '추정' 라벨).
 */
export function estimateLongSharePct(input: { funding8h: number; change24h: number; takerDelta: number }): number {
  const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(hi, v));
  const funding = clamp(input.funding8h / 0.05, -1, 1) * 16;
  const trend = clamp(input.change24h / 8, -1, 1) * 18;
  const taker = clamp(input.takerDelta, -1, 1) * 10;
  return Math.round(clamp(50 + funding + trend + taker, 15, 85));
}

/** 롱숏 통계 원본을 읽을 수 있는가 — 비트겟 공개 API 는 CORS 가 열려 있어 항상 true */
export function rubikAvailable(): boolean {
  return true;
}
