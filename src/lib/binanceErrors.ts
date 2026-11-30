/**
 * 바이낸스 USDⓈ-M 선물 주문 오류 → 한글 안내 (v1.6.0).
 *
 * 바이낸스는 `{"code":-2019,"msg":"Margin is insufficient."}` 처럼 **음수 코드**와
 * 영문 메시지만 돌려준다. 사용자는 "왜 안 들어갔는지"를 알아야 다음 판단을 할 수 있으므로,
 * 화면·로그·알림에는 **항상 쉬운 한글 설명을 앞세우고** 원문 코드를 뒤에 붙인다.
 *
 * 같은 규칙이 안드로이드 네이티브(`BinanceErrors.java`)에도 있다 — 네이티브가 재시도·보정까지
 * 끝낸 뒤의 최종 사유도 같은 문장으로 내려온다. 두 구현의 코드 목록은
 * `scripts/compat-check.ts`가 고정한다.
 */

export type BinanceErrorKind =
  | 'auth'
  | 'clock'
  | 'signature'
  | 'insufficient'
  | 'min-order'
  | 'qty'
  | 'price-tick'
  | 'tpsl'
  | 'symbol'
  | 'leverage'
  | 'position-mode'
  | 'reduce-only'
  | 'duplicate'
  | 'restricted'
  | 'rate-limit'
  | 'retry'
  | 'unknown';

export interface BinanceErrorKo {
  code: string;
  kind: BinanceErrorKind;
  text: string;
}

interface ErrorInfo {
  kind: BinanceErrorKind;
  text: string;
}

/** 코드 → 한글 안내. 키는 문자열(`-2015`)로 둔다 — 거래소 JSON 도 문자열/숫자가 섞여 온다. */
const TABLE: Record<string, ErrorInfo> = {
  /* --- 키·권한 --- */
  '-2014': { kind: 'auth', text: '바이낸스 API Key 형식이 올바르지 않습니다 — 키를 다시 복사해 붙여넣어 주세요.' },
  '-2015': {
    kind: 'auth',
    text: 'API Key·Secret이 맞지 않거나 IP·선물 권한이 없습니다 — 바이낸스 API 관리에서 선물(Futures) 권한을 켜고 IP 제한을 확인해 주세요.',
  },
  '-1002': { kind: 'auth', text: 'API 키가 서명되지 않았습니다 — 바이낸스 API 관리에서 키 상태를 확인해 주세요.' },
  '-1099': { kind: 'auth', text: 'API 키가 비활성 상태입니다 — 바이낸스 API 관리에서 다시 활성화해 주세요.' },
  '-2008': { kind: 'auth', text: 'API Key가 올바르지 않습니다 — 바이낸스 API 관리에서 키를 다시 확인해 주세요.' },
  '-2027': { kind: 'auth', text: '사용할 수 없는 API 키입니다 — 새 키를 발급해 다시 연결해 주세요.' },
  /* --- 서명·시간 --- */
  '-1021': {
    kind: 'clock',
    text: '휴대폰 시각이 바이낸스 서버와 어긋났습니다 — 설정에서 자동 시간(네트워크 시간)을 켜 주세요.',
  },
  '-1022': { kind: 'signature', text: 'API 서명이 거절됐습니다 — Secret을 다시 붙여넣어 주세요.' },
  '-1006': { kind: 'retry', text: '바이낸스 응답을 받지 못했습니다 — 잠시 뒤 자동으로 다시 시도합니다.' },
  '-1001': { kind: 'retry', text: '바이낸스 연결이 끊겼습니다 — 잠시 뒤 자동으로 다시 시도합니다.' },
  '-1003': { kind: 'rate-limit', text: '요청이 너무 잦습니다 — 감시 주기를 늘리거나 잠시 기다려 주세요.' },
  '-1015': { kind: 'rate-limit', text: '요청 한도를 넘었습니다 — 잠시 기다린 뒤 다시 시도합니다.' },
  /* --- 잔고·수량·금액 --- */
  '-2019': { kind: 'insufficient', text: '가용 USDT 증거금이 부족합니다 — 리스크 %나 레버리지를 줄여 주세요.' },
  '-2018': { kind: 'insufficient', text: '지갑 잔고가 부족합니다 — 바이낸스 선물 지갑에 USDT를 넣어 주세요.' },
  '-4164': {
    kind: 'min-order',
    text: '주문 금액이 바이낸스 최소 주문 금액(보통 5 USDT)에 못 미칩니다 — 리스크 %를 키워 주세요.',
  },
  '-1013': {
    kind: 'qty',
    text: '주문 수량·금액이 거래소 필터(LOT_SIZE·MIN_NOTIONAL)와 맞지 않습니다 — COTA가 수량 단위로 다시 맞춥니다.',
  },
  '-4003': { kind: 'qty', text: '주문 수량이 거래소 최소 거래 수량보다 작습니다 — 리스크 %를 키워 주세요.' },
  '-4005': { kind: 'qty', text: '주문 수량이 한 번에 낼 수 있는 최대 수량을 넘었습니다 — 리스크 %를 줄여 주세요.' },
  '-1111': {
    kind: 'price-tick',
    text: '주문 가격·목표가·손절가의 정밀도가 거래소 규칙과 맞지 않습니다 — COTA가 호가 단위로 보정해 다시 시도합니다.',
  },
  '-4014': { kind: 'price-tick', text: '주문 가격이 거래소 가격 필터를 벗어났습니다 — COTA가 호가 단위로 보정합니다.' },
  /* --- 레버리지·증거금 모드 --- */
  '-4028': { kind: 'leverage', text: '레버리지가 거래소 허용 범위를 벗어났습니다 — 레버리지 상한을 낮춰 주세요.' },
  '-4045': { kind: 'leverage', text: '이 종목의 최대 레버리지를 넘었습니다 — 레버리지 상한을 낮춰 주세요.' },
  '-4046': { kind: 'retry', text: '증거금 모드가 이미 원하는 값입니다 — COTA가 그대로 진행합니다.' },
  '-4059': { kind: 'retry', text: '포지션 모드가 이미 원하는 값입니다 — COTA가 그대로 진행합니다.' },
  '-4061': { kind: 'position-mode', text: '주문 방향과 포지션 모드가 맞지 않습니다 — COTA가 계좌 모드에 맞춰 다시 주문합니다.' },
  '-4067': { kind: 'position-mode', text: '포지션 모드(단방향/양방향)가 주문과 맞지 않습니다 — COTA가 다시 판별해 주문합니다.' },
  '-4400': { kind: 'position-mode', text: '주문의 포지션 방향이 계좌 설정과 맞지 않습니다 — COTA가 포지션 방향을 다시 맞춥니다.' },
  /* --- TP/SL·주문 형태 --- */
  '-2021': {
    kind: 'tpsl',
    text: '목표가/손절가가 현재가에 너무 가까워 즉시 체결될 주문으로 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.',
  },
  '-2020': { kind: 'tpsl', text: '손절가가 이미 지나 버렸습니다 — COTA가 현재가 기준으로 다시 맞춥니다.' },
  '-4131': {
    kind: 'tpsl',
    text: '목표가/손절가가 현재가와 너무 가까워 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.',
  },
  '-4509': { kind: 'tpsl', text: '목표가(TP)가 이미 지나 버렸습니다 — COTA가 현재가 기준으로 다시 맞춥니다.' },
  '-2022': { kind: 'reduce-only', text: '축소 전용(reduceOnly) 주문이 거절됐습니다 — 보유 수량과 방향을 다시 확인합니다.' },
  '-2010': { kind: 'retry', text: '바이낸스가 주문을 거절했습니다 — 잠시 뒤 자동으로 다시 시도합니다.' },
  '-2011': { kind: 'duplicate', text: '같은 주문이 이미 처리됐습니다 — 중복 주문을 막았습니다.' },
  '-4116': { kind: 'duplicate', text: '중복된 clientOrderId 입니다 — COTA가 새 주문 번호로 다시 시도합니다.' },
  /* --- 종목·계좌 --- */
  '-1121': { kind: 'symbol', text: '바이낸스에 없는 종목입니다 — 오늘 감시에서 제외합니다.' },
  '-1125': { kind: 'retry', text: '바이낸스 세션이 만료됐습니다 — 다시 연결합니다.' },
  '-1102': { kind: 'retry', text: '필수 파라미터가 빠졌습니다 — COTA가 값을 채워 다시 시도합니다.' },
  '-1100': { kind: 'retry', text: '허용되지 않는 문자가 포함됐습니다 — COTA가 값을 정리해 다시 시도합니다.' },
  '-1000': { kind: 'retry', text: '바이낸스 서버가 잠시 응답하지 않습니다 — 잠시 뒤 다시 시도합니다.' },
  '-4104': { kind: 'symbol', text: '이 종목은 현재 거래할 수 없습니다 — 오늘 감시에서 제외합니다.' },
  '-4411': { kind: 'restricted', text: '바이낸스가 이 주문을 제한했습니다 — 계정 상태를 확인해 주세요.' },
};

/** 원문 규칙 — 코드가 낯설어도 영문 메시지로 분류한다. */
const MESSAGE_RULES: Array<{ re: RegExp; kind: BinanceErrorKind; text: string }> = [
  { re: /(insufficient margin|margin is insufficient)/i, kind: 'insufficient', text: '가용 USDT 증거금이 부족합니다 — 리스크 %나 레버리지를 줄여 주세요.' },
  {
    re: /(invalid api[- ]?key|api-key format|signature)/i,
    kind: 'auth',
    text: 'API Key·Secret이 맞지 않습니다 — 바이낸스 API 관리에서 키를 다시 확인해 주세요.',
  },
  {
    re: /(timestamp for this request)/i,
    kind: 'clock',
    text: '휴대폰 시각이 바이낸스 서버와 어긋났습니다 — 설정에서 자동 시간을 켜 주세요.',
  },
  {
    re: /(quantity|lot size|min ?notional|notional)/i,
    kind: 'qty',
    text: '주문 수량·금액이 거래소 규칙과 맞지 않습니다 — COTA가 수량 단위로 다시 맞춥니다.',
  },
  {
    re: /(price filter|tick size|precision)/i,
    kind: 'price-tick',
    text: '가격의 정밀도가 거래소 규칙과 맞지 않습니다 — COTA가 호가 단위로 보정합니다.',
  },
  {
    re: /(would immediately trigger|take profit|stop price)/i,
    kind: 'tpsl',
    text: '목표가/손절가가 현재가와 너무 가까워 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.',
  },
  {
    re: /(position side|hedge mode|dual side)/i,
    kind: 'position-mode',
    text: '주문 방향과 포지션 모드가 맞지 않습니다 — COTA가 계좌 모드에 맞춰 다시 주문합니다.',
  },
  { re: /(reduce ?only)/i, kind: 'reduce-only', text: '축소 전용(reduceOnly) 주문이 거절됐습니다 — 보유 수량과 방향을 다시 확인합니다.' },
  { re: /(rate limit|too many requests|banned)/i, kind: 'rate-limit', text: '요청이 너무 잦습니다 — 감시 주기를 늘리거나 잠시 기다려 주세요.' },
];

/** 코드·원문 → 한글 안내 */
export function explainBinanceError(code: string | number | null | undefined, rawMessage?: string | null): BinanceErrorKo {
  const c = String(code ?? '').trim();
  const hit = c ? TABLE[c] : undefined;
  if (hit) return { code: c, kind: hit.kind, text: hit.text };
  const raw = String(rawMessage ?? '').trim();
  if (raw) {
    for (const rule of MESSAGE_RULES) {
      if (rule.re.test(raw)) return { code: c, kind: rule.kind, text: rule.text };
    }
  }
  if (c.startsWith('guard:')) {
    return { code: c, kind: 'min-order', text: raw || 'COTA가 주문 전에 안전 규칙으로 막았습니다.' };
  }
  return {
    code: c,
    kind: 'unknown',
    text: raw
      ? `바이낸스가 주문을 거절했습니다 — ${raw}`
      : '바이낸스가 주문을 거절했습니다(사유 미확인) — 잠시 후 자동으로 다시 시도합니다.',
  };
}

/** 화면·로그에 그대로 남기는 한 줄 — `한글 설명 (코드 -2019 · 원문 …)` */
export function formatBinanceErrorKo(code: string | number | null | undefined, rawMessage?: string | null): string {
  const info = explainBinanceError(code, rawMessage);
  if (info.code.startsWith('guard:')) return info.text;
  const raw = String(rawMessage ?? '').trim();
  const tail: string[] = [];
  if (info.code) tail.push(`코드 ${info.code}`);
  if (raw && !info.text.includes(raw)) tail.push(`원문 ${raw}`);
  return tail.length ? `${info.text} (${tail.join(' · ')})` : info.text;
}

/* ---------------- 자동 복구 분류 ---------------- */

const kindsOf = (k: BinanceErrorKind) => (code: string | number | null | undefined, msg?: string | null) =>
  explainBinanceError(code, msg).kind === k;

/** 증거금 부족 → 가용 잔고의 95%로 수량을 줄여 재시도 */
export const isBinanceInsufficientError = kindsOf('insufficient');
/** 수량·최소 금액 → 계약 정보 재조회 후 수량 재계산 */
export const isBinanceSizeError = (code: string | number | null | undefined, msg?: string | null) => {
  const kind = explainBinanceError(code, msg).kind;
  return kind === 'qty' || kind === 'min-order';
};
/** 가격 정밀도 → exchangeInfo tickSize 로 재보정 */
export const isBinancePriceTickError = kindsOf('price-tick');
/** TP/SL → 안전 여유를 두고 다시 맞춤 */
export const isBinanceTpSlError = kindsOf('tpsl');
/** 종목 자체를 쓸 수 없음 → 오늘 제외 목록 */
export const isBinanceSymbolError = kindsOf('symbol');
/** 키·권한 — 재시도해도 결과가 같다 */
export const isBinanceAuthError = kindsOf('auth');
/** 일시 오류 — 잠깐 뒤 같은 주문을 다시 보낸다 */
export const isBinanceRetryableError = (code: string | number | null | undefined, msg?: string | null) => {
  const kind = explainBinanceError(code, msg).kind;
  return kind === 'retry' || kind === 'rate-limit';
};
