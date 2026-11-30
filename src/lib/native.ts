import { Capacitor, registerPlugin } from '@capacitor/core';
import type { PlaceOrderParams } from './autotrade';
import type { Exchange } from './exchange';

interface AppShellPlugin {
  saveImage(options: { base64: string; fileName: string }): Promise<{ uri: string }>;
  shareImage(options: { base64: string; fileName: string }): Promise<void>;
  openExternal(options: { url: string }): Promise<void>;
  /** 비트겟 선물 화면을 비트겟 안드로이드 앱으로 바로 연다 */
  openBitgetFutures(options: { symbol: string; url: string }): Promise<{ via: string; installed?: boolean }>;
  appInfo(): Promise<{ versionName: string; versionCode: number; packageName: string }>;
  /** 알림 권한 현재 상태 (Android 13+ POST_NOTIFICATIONS) */
  notificationPermission(): Promise<{ granted: boolean; supported: boolean }>;
  /** Android 13+ 런타임 알림 권한 요청 */
  requestNotificationPermission(): Promise<{ granted: boolean; supported: boolean }>;
  /** 상단 알림바에 시그널 알림 표시 (탭하면 앱 열림) */
  notifySignal(options: { title: string; body: string; id?: number }): Promise<void>;
  /** Android 8.0+ '출처를 알 수 없는 앱 설치' 허용 여부 */
  canInstallPackages(): Promise<{ allowed: boolean; sdk?: number }>;
  /** 설치 허용 설정 화면으로 이동 */
  openInstallPermissionSettings(): Promise<{ opened: boolean }>;
  /** APK를 앱 캐시에 받아 설치 화면을 연다 */
  downloadAndInstallApk(options: { url: string; fileName?: string }): Promise<ApkInstallResult>;
  /** 네이티브 → 웹 진행률 이벤트 */
  addListener(
    eventName: 'apkProgress',
    listener: (data: ApkProgress) => void,
  ): Promise<{ remove: () => Promise<void> }>;

  /* ---------------- 🤖 비트겟 자동매매 (v1.5.0+) ---------------- */
  /** API Key·Secret·Passphrase를 앱 전용 저장소(SharedPreferences)에 저장 — JS로 원문이 돌아오지 않는다 */
  bitgetSaveKeys(options: { apiKey: string; secret: string; passphrase: string; demo: boolean }): Promise<BitgetKeyState>;
  bitgetHasKeys(): Promise<BitgetKeyState>;
  bitgetClearKeys(): Promise<BitgetKeyState>;
  /** 키 유효성 + USDT 잔고 */
  bitgetTestConnection(): Promise<BitgetAccount>;
  bitgetGetPositions(): Promise<BitgetPositionsResult>;
  bitgetPlaceOrder(options: PlaceOrderParams & { leverage: number; holdMode?: string }): Promise<BitgetOrderResult>;
  /**
   * 과거 포지션(체결) 내역 — **선택 메서드**.
   * 이 메서드가 없는 APK(현재 배포본 포함)에서는 호출이 거절되고, 웹은 매매일지로 대신 분석한다.
   * (`src/lib/tradeDnaSource.ts` → `loadRealAccountHistory`)
   */
  bitgetPositionHistory?(options: { days?: number }): Promise<{ ok: boolean; rows?: Array<Record<string, unknown>>; error?: string }>;
  /** 보유 포지션 시장가 청산 — posSide/reduceOnly 규칙은 네이티브가 계좌 모드에 맞춰 고른다 */
  bitgetClosePosition(options: {
    symbol: string;
    holdSide: string;
    size: string;
    holdMode?: string;
    clientOid?: string;
  }): Promise<BitgetOrderResult>;
  /** 24시간 포그라운드 감시 서비스 */
  autoTradeStart(options: { config: string; plans: string; exitSignals?: string; exchange?: string }): Promise<AutoTradeNativeStatus>;
  autoTradeStop(options?: { exchange?: string }): Promise<AutoTradeNativeStatus>;
  /** 웹 엔진의 최신 설정·감시 목록·반대 시그널을 서비스에 넘긴다 */
  autoTradeSync(options: { config: string; plans: string; exitSignals?: string; exchange?: string }): Promise<AutoTradeNativeStatus>;
  autoTradeStatus(options?: { exchange?: string }): Promise<AutoTradeNativeStatus>;
  /** 1일 손실 한도 초기화 — 지금 잔고를 다시 조회해 오늘 기준선으로 잡고 잠금을 푼다(v1.5.4) */
  autoTradeResetDailyLimit(options?: { exchange?: string }): Promise<
    AutoTradeNativeStatus & { ok: boolean; dayStartEquity?: number }
  >;

  /* ---------------- 🟡 바이낸스 선물 (v1.6.0) ----------------
   * 비트겟과 같은 결과 모양(BitgetKeyState / BitgetAccount / BitgetPosition)을 돌려준다 —
   * 화면·훅은 거래소를 몰라도 같은 코드로 그린다. Secret 원문은 여전히 웹뷰로 오지 않는다. */
  binanceSaveKeys(options: { apiKey: string; secret: string; demo: boolean }): Promise<BitgetKeyState>;
  binanceHasKeys(): Promise<BitgetKeyState>;
  binanceClearKeys(): Promise<BitgetKeyState>;
  binanceTestConnection(): Promise<BitgetAccount>;
  binanceGetPositions(): Promise<BitgetPositionsResult>;
  binancePlaceOrder(options: PlaceOrderParams & { leverage: number; holdMode?: string }): Promise<BitgetOrderResult>;
  binanceClosePosition(options: { symbol: string; holdSide: string; size: string; holdMode?: string; clientOid?: string }): Promise<BitgetOrderResult>;
  addListener(
    eventName: 'autoTradeEvent',
    listener: (data: AutoTradeNativeStatus) => void,
  ): Promise<{ remove: () => Promise<void> }>;

  /* ---------------- 🔔 백그라운드 알림 (v1.5.8+) ---------------- */
  /** 맞춤 알림·설정·경제지표 일정·시그널 범위를 AlertStore 에 저장하고 감시 서비스를 동기화한다 */
  alertsSync(options: {
    alerts: string;
    settings: string;
    macro: string;
    target: string;
    refreshSec: number;
    master: boolean;
  }): Promise<AlertServiceStatus>;
  /** 백그라운드 감시 서비스 상태 */
  alertStatus(): Promise<AlertServiceStatus>;
  /** 테스트 알림 — 4개 채널(시그널·지정가·지표·뉴스) 중 하나로 폰 상단에 표시 */
  alertTest(options?: { kind?: string }): Promise<{ shown: boolean; channel?: string }>;
  /** 감시 중지 — 설정(마스터·조건)은 그대로 두고 서비스만 멈춘다(로그아웃 등) */
  alertsStop(): Promise<AlertServiceStatus>;
}

export interface AlertServiceStatus {
  /** 서비스가 살아 있는가 */
  running: boolean;
  /** 마지막 점검 시각(ms) */
  lastCheckAt?: number;
  /** 이번 주기에 확인한 조건 수 */
  checked?: number;
  /** 누적 발송 알림 수 */
  sent?: number;
  /** 마지막 오류 */
  error?: string;
  /** 설치본이 알림 서비스를 지원하는가 */
  supported?: boolean;
}

export interface ApkProgress {
  /** 0~100 */
  progress: number;
  bytes?: number;
  total?: number;
}

export interface ApkInstallResult {
  started: boolean;
  needsPermission?: boolean;
  bytes?: number;
  path?: string;
}

/* ------------------------------------------------------------------ *
 * 🤖 비트겟 자동매매 브리지 타입
 * ------------------------------------------------------------------ */

export interface BitgetKeyState {
  hasKeys: boolean;
  demo: boolean;
  /** 예: bg_9f3k••••••2c7d — 원문은 절대 JS로 오지 않는다 */
  apiKeyMasked?: string;
  /** Secret 저장 여부 — 원문은 절대 JS로 오지 않는다 */
  secretSet?: boolean;
  /** Passphrase 저장 여부 — 저장했는데 화면이 '—' 로 보이던 문제(v1.5.1)의 판정 값 */
  passphraseSet?: boolean;
  /** 판별된 비트겟 계정 종류 — "uta"(통합 v3) / "classic"(클래식 v2) / "unknown" */
  accountMode?: string;
  savedAt?: number;
}

export interface BitgetAccount {
  ok: boolean;
  demo?: boolean;
  /** USDT 자산(equity) */
  equity?: number;
  available?: number;
  unrealizedPL?: number;
  /** 포지션 모드: one_way_mode / hedge_mode */
  posMode?: string;
  /** 오늘의 손실 기준 equity — 네이티브가 저장한 값(v1.5.4) */
  dayStartEquity?: number;
  /** 기준선 날짜(KST YYYY-MM-DD) */
  dayKey?: string;
  /** 비트겟 계정 종류 — "uta"(통합계정, v3) / "classic"(클래식, v2) / "unknown" */
  accountMode?: string;
  error?: string;
  code?: string;
}

export interface BitgetPosition {
  symbol: string;
  holdSide: 'long' | 'short' | string;
  total: number;
  openPriceAvg: number;
  markPrice: number;
  unrealizedPL: number;
  leverage: number;
  marginSize: number;
  liquidationPrice: number;
  presetStopSurplusPrice?: number;
  presetStopLossPrice?: number;
  ctime: number;
}

export interface BitgetPositionsResult {
  ok: boolean;
  positions: BitgetPosition[];
  error?: string;
  code?: string;
}

export interface BitgetOrderResult {
  ok: boolean;
  orderId?: string;
  clientOid?: string;
  /** 서버가 돌려준 주문 파라미터(디버그용) */
  tradeSide?: string;
  /** 한글 설명(error)과 원문(거래소 영문 메시지) — 원문은 표기에만 쓴다(v1.5.5) */
  error?: string;
  raw?: string;
  code?: string;
  /** 실패 전에 네이티브가 스스로 했던 보정(한글) — 로그에 그대로 남긴다 */
  recovery?: string[];
}

export interface AutoTradeNativeStatus {
  running: boolean;
  /** 이 상태가 어느 거래소의 것인가 — "bitget" | "binance" (v1.6.0) */
  exchange?: string;
  /** 서비스가 살아 있는가(포그라운드 알림 표시 중) */
  service?: boolean;
  mode?: 'demo' | 'live';
  armed?: number;
  openPositions?: number;
  equity?: number | null;
  /** 가용 잔고 — 서비스가 주기마다 저장한 최신 값(v1.5.4) */
  available?: number | null;
  /** 미실현 손익 — 서비스가 주기마다 저장한 최신 값(v1.5.4) */
  unrealizedPL?: number | null;
  dailyPnl?: number | null;
  /** 오늘의 손실 기준 equity — 웹이 이 값으로 기준선을 맞춘다(v1.5.4) */
  dayStartEquity?: number | null;
  /** 기준선 날짜(KST YYYY-MM-DD) */
  dayKey?: string;
  dailyLocked?: boolean;
  lastTickAt?: number;
  /** 50% 반익절을 이미 마친 포지션 키(`SYMBOL|side`) — v1.5.6 */
  partialTpDone?: string[];
  /** 1일 손실 한도로 서비스가 스스로 꺼졌는지 — 웹 설정도 같이 꺼야 배지가 맞는다 */
  enabled?: boolean;
  log?: { at: number; level: string; text: string }[];
  error?: string;
}

const AppShell = registerPlugin<AppShellPlugin>('AppShell');

export const isNativeApp = () => Capacitor.isNativePlatform();

function blobToDataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result ?? ''));
    reader.onerror = () => reject(reader.error ?? new Error('이미지를 읽을 수 없습니다'));
    reader.readAsDataURL(blob);
  });
}

/** 안드로이드 앱: 갤러리(Pictures/COTA)에 PNG 저장 */
export async function saveImageToDevice(blob: Blob, fileName: string): Promise<void> {
  const base64 = await blobToDataUrl(blob);
  await AppShell.saveImage({ base64, fileName });
}

/** 안드로이드 앱: 공유 시트로 PNG 전달 */
export async function shareImageFromDevice(blob: Blob, fileName: string): Promise<void> {
  const base64 = await blobToDataUrl(blob);
  await AppShell.shareImage({ base64, fileName });
}

/** 안드로이드 앱: 외부 링크를 시스템 브라우저로 열기(APK 다운로드 등) */
export async function openExternalUrl(url: string): Promise<void> {
  if (isNativeApp()) {
    await AppShell.openExternal({ url });
    return;
  }
  window.open(url, '_blank', 'noopener');
}

/** 비트겟 선물 화면 열기 — 앱(안드로이드 APK)에서는 비트겟 앱으로, 웹에서는 새 탭으로.
 *  네이티브 경로: 앱 링크 → 커스텀 딥링크 → 비트겟 앱 실행 → (앱이 없을 때만) 브라우저 */
export async function openBitgetFutures(symbol: string, url: string): Promise<string> {
  if (!isNativeApp()) {
    window.open(url, '_blank', 'noopener');
    return 'web';
  }
  try {
    const res = await AppShell.openBitgetFutures({ symbol, url });
    return res?.via ?? 'browser';
  } catch {
    await AppShell.openExternal({ url });
    return 'browser';
  }
}

/** 안드로이드 앱: 알림 권한 상태 */
export async function nativeNotificationPermission(): Promise<{ granted: boolean; supported: boolean }> {
  if (!isNativeApp()) return { granted: false, supported: false };
  try {
    return await AppShell.notificationPermission();
  } catch {
    return { granted: false, supported: false };
  }
}

/** 안드로이드 앱: Android 13+ 런타임 알림 권한 요청 */
export async function requestNativeNotificationPermission(): Promise<{ granted: boolean; supported: boolean }> {
  if (!isNativeApp()) return { granted: false, supported: false };
  try {
    return await AppShell.requestNotificationPermission();
  } catch {
    return { granted: false, supported: false };
  }
}

/** 안드로이드 앱: 네이티브 알림바에 시그널 알림 표시 */
export async function showNativeNotification(title: string, body: string, id: number): Promise<void> {
  await AppShell.notifySignal({ title, body, id });
}

/** 안드로이드 앱: 설치된 APK 버전 */
export async function nativeAppInfo(): Promise<{ versionName: string; versionCode: number } | null> {
  if (!isNativeApp()) return null;
  try {
    const info = await AppShell.appInfo();
    return { versionName: info.versionName, versionCode: info.versionCode };
  } catch {
    return null;
  }
}

/* ------------------------------------------------------------------ *
 * 앱 안에서 바로 업데이트 (v1.4.0+)
 * ------------------------------------------------------------------ */

/** Android 8.0+ 에서 패키지 설치 허용 여부. 웹에서는 false. */
export async function canInstallApk(): Promise<boolean> {
  if (!isNativeApp()) return false;
  try {
    const res = await AppShell.canInstallPackages();
    return !!res?.allowed;
  } catch {
    return false;
  }
}

/** '출처를 알 수 없는 앱 설치' 허용 설정 화면 열기 */
export async function openInstallPermissionSettings(): Promise<void> {
  if (!isNativeApp()) return;
  try {
    await AppShell.openInstallPermissionSettings();
  } catch {
    /* 설정 화면을 열 수 없는 기기 */
  }
}

/**
 * 앱 안에서 APK 다운로드 → 설치 화면.
 * 진행률(0~100%)은 onProgress 로 흘려보낸다. 설치 권한이 없으면 needsPermission=true 로 돌아온다.
 */
export async function downloadAndInstallApk(
  url: string,
  onProgress?: (pct: number) => void,
): Promise<ApkInstallResult> {
  if (!isNativeApp()) {
    window.open(url, '_blank', 'noopener');
    return { started: false };
  }
  let handle: { remove: () => Promise<void> } | null = null;
  if (onProgress) {
    try {
      handle = await AppShell.addListener('apkProgress', (data) => {
        if (typeof data?.progress === 'number') onProgress(Math.max(0, Math.min(100, data.progress)));
      });
    } catch {
      handle = null;
    }
  }
  try {
    return await AppShell.downloadAndInstallApk({ url, fileName: 'bitget-crt-scanner.apk' });
  } finally {
    if (handle) void handle.remove();
  }
}

/* ------------------------------------------------------------------ *
 * 🤖 비트겟 자동매매 (v1.5.0+)
 *
 *  Private API 서명·주문은 **안드로이드 네이티브**에서만 일어난다.
 *  웹은 명령과 결과(마스킹·잔고·포지션·로그)만 주고받고, Secret은 웹뷰로 내려오지 않는다.
 *  브라우저(웹 배포본)에서는 모든 함수가 `supported:false`로 끝나고, 화면은 모의 시뮬레이션으로 동작한다.
 * ------------------------------------------------------------------ */

export interface AutoTradeBridgeInfo {
  supported: boolean;
}

/** 자동매매 브리지 사용 가능 여부 — 앱(APK)에서만 true */
export function autoTradeSupported(): boolean {
  return isNativeApp();
}

export interface SaveKeysResult extends BitgetKeyState {
  supported: boolean;
  error?: string;
}

export async function bitgetSaveKeys(input: {
  apiKey: string;
  secret: string;
  passphrase: string;
  demo: boolean;
}): Promise<SaveKeysResult> {
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: input.demo };
  try {
    const res = await AppShell.bitgetSaveKeys(input);
    return { supported: true, ...res };
  } catch (e) {
    return { supported: true, hasKeys: false, demo: input.demo, error: errText(e) };
  }
}

/**
 * 이 설치본(APK)에 자동매매 브리지가 있는지 — v1.4.0 이하 앱은 메서드가 없어 호출이 거절된다.
 * (웹은 항상 최신이지만, 앱은 사용자가 업데이트해야 네이티브 기능이 생긴다)
 */
export async function bitgetBridgeAvailable(): Promise<boolean> {
  if (!isNativeApp()) return true;
  try {
    await AppShell.bitgetHasKeys();
    return true;
  } catch {
    return false;
  }
}

export async function bitgetKeyState(): Promise<BitgetKeyState & { supported: boolean }> {
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: true };
  try {
    return { supported: true, ...(await AppShell.bitgetHasKeys()) };
  } catch {
    return { supported: true, hasKeys: false, demo: true };
  }
}

export async function bitgetClearKeys(): Promise<BitgetKeyState & { supported: boolean }> {
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: true };
  try {
    return { supported: true, ...(await AppShell.bitgetClearKeys()) };
  } catch {
    return { supported: true, hasKeys: false, demo: true };
  }
}

export async function bitgetTestConnection(): Promise<BitgetAccount | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.bitgetTestConnection();
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

/** 과거 포지션 조회 결과 — 브리지가 없는 설치본은 `bridge-missing` 으로 돌아온다. */
export type BitgetHistoryFetch =
  | { ok: true; rows: Array<Record<string, unknown>> }
  | { ok: false; reason: 'bridge-missing' | 'error'; error?: string };

/**
 * 비트겟 과거 포지션 내역(최근 N일).
 *  · 이 APK 에 `bitgetPositionHistory` 가 없으면 호출이 거절된다 → `bridge-missing`.
 *  · 웹에서는 네이티브에 접근할 수 없다 → `bridge-missing`.
 */
export async function bitgetHistory(days = 90): Promise<BitgetHistoryFetch> {
  if (!isNativeApp()) return { ok: false, reason: 'bridge-missing', error: '웹에서는 네이티브 브리지를 쓸 수 없습니다' };
  try {
    const res = await AppShell.bitgetPositionHistory?.({ days });
    if (!res) return { ok: false, reason: 'bridge-missing', error: '브리지 메서드가 없습니다' };
    if (!res.ok) return { ok: false, reason: 'error', error: res.error ?? '과거 포지션을 불러오지 못했습니다' };
    return { ok: true, rows: res.rows ?? [] };
  } catch (e) {
    const text = errText(e);
    if (/not implemented|not available|Unable to find/i.test(text)) {
      return { ok: false, reason: 'bridge-missing', error: text };
    }
    return { ok: false, reason: 'error', error: text };
  }
}

export async function bitgetPositions(): Promise<BitgetPositionsResult> {
  if (!isNativeApp()) return { ok: false, positions: [], error: '앱에서만 조회할 수 있습니다' };
  try {
    return await AppShell.bitgetGetPositions();
  } catch (e) {
    return { ok: false, positions: [], error: errText(e) };
  }
}

export async function bitgetPlaceOrder(
  params: PlaceOrderParams & { leverage: number; holdMode?: string },
): Promise<BitgetOrderResult> {
  if (!isNativeApp()) {
    return { ok: false, error: '브라우저에서는 실제 주문을 넣을 수 없습니다 (모의 시뮬레이션만)' };
  }
  try {
    return await AppShell.bitgetPlaceOrder(params);
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

export async function bitgetClosePosition(input: {
  symbol: string;
  holdSide: string;
  size: string;
  holdMode?: string;
  clientOid?: string;
}): Promise<BitgetOrderResult> {
  if (!isNativeApp()) {
    return { ok: false, error: '브라우저에서는 포지션을 청산할 수 없습니다 (앱에서만 가능)' };
  }
  try {
    return await AppShell.bitgetClosePosition(input);
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

/* ------------------------------------------------------------------ *
 * 🏦 거래소 공통 키·계좌·주문 브리지 (v1.6.0)
 *
 *  · 비트겟은 v1.5.x 의 `bitget*` 메서드를 그대로 부르고, 바이낸스는 새 `binance*` 메서드를 부른다.
 *  · 화면·훅은 거래소를 몰라도 같은 결과 모양(BitgetKeyState / BitgetAccount / BitgetPosition)으로 그린다.
 *  · v1.5.8 이하 APK 에는 `binance*` 가 없다 → 호출이 거절되고 화면은 '앱 업데이트 필요'로 안내한다.
 *  · Secret 은 어느 쪽도 웹뷰로 내려오지 않는다 — 저장 여부(불리언)와 마스킹만.
 * ------------------------------------------------------------------ */

export interface SaveExchangeKeysResult extends BitgetKeyState {
  supported: boolean;
  error?: string;
}

export async function saveExchangeKeys(
  exchange: Exchange,
  input: { apiKey: string; secret: string; passphrase: string; demo: boolean },
): Promise<SaveExchangeKeysResult> {
  if (exchange === 'bitget') return bitgetSaveKeys(input);
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: input.demo };
  if (!input.apiKey.trim() || !input.secret.trim()) {
    return { supported: true, hasKeys: false, demo: input.demo, error: 'API Key와 Secret Key를 모두 입력해 주세요.' };
  }
  try {
    const res = await AppShell.binanceSaveKeys({ apiKey: input.apiKey, secret: input.secret, demo: input.demo });
    return { supported: true, ...res };
  } catch (e) {
    return { supported: true, hasKeys: false, demo: input.demo, error: errText(e) };
  }
}

/** 이 설치본에 해당 거래소 브리지가 있는지 — 구버전 APK 는 false */
export async function exchangeBridgeAvailable(exchange: Exchange): Promise<boolean> {
  if (exchange === 'bitget') return bitgetBridgeAvailable();
  if (!isNativeApp()) return true;
  try {
    await AppShell.binanceHasKeys();
    return true;
  } catch {
    return false;
  }
}

export async function exchangeKeyState(exchange: Exchange): Promise<BitgetKeyState & { supported: boolean }> {
  if (exchange === 'bitget') return bitgetKeyState();
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: true };
  try {
    return { supported: true, ...(await AppShell.binanceHasKeys()) };
  } catch {
    return { supported: true, hasKeys: false, demo: true };
  }
}

export async function clearExchangeKeys(exchange: Exchange): Promise<BitgetKeyState & { supported: boolean }> {
  if (exchange === 'bitget') return bitgetClearKeys();
  if (!isNativeApp()) return { supported: false, hasKeys: false, demo: true };
  try {
    return { supported: true, ...(await AppShell.binanceClearKeys()) };
  } catch {
    return { supported: true, hasKeys: false, demo: true };
  }
}

export async function testExchangeConnection(exchange: Exchange): Promise<BitgetAccount | null> {
  if (exchange === 'bitget') return bitgetTestConnection();
  if (!isNativeApp()) return null;
  try {
    return await AppShell.binanceTestConnection();
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

export async function exchangePositions(exchange: Exchange): Promise<BitgetPositionsResult> {
  if (exchange === 'bitget') return bitgetPositions();
  if (!isNativeApp()) return { ok: false, positions: [], error: '앱에서만 조회할 수 있습니다' };
  try {
    return await AppShell.binanceGetPositions();
  } catch (e) {
    return { ok: false, positions: [], error: errText(e) };
  }
}

export async function placeExchangeOrder(
  exchange: Exchange,
  params: PlaceOrderParams & { leverage: number; holdMode?: string },
): Promise<BitgetOrderResult> {
  if (exchange === 'bitget') return bitgetPlaceOrder(params);
  if (!isNativeApp()) {
    return { ok: false, error: '브라우저에서는 실제 주문을 넣을 수 없습니다 (모의 시뮬레이션만)' };
  }
  try {
    return await AppShell.binancePlaceOrder(params);
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

export async function closeExchangePosition(
  exchange: Exchange,
  input: { symbol: string; holdSide: string; size: string; holdMode?: string; clientOid?: string },
): Promise<BitgetOrderResult> {
  if (exchange === 'bitget') return bitgetClosePosition(input);
  if (!isNativeApp()) {
    return { ok: false, error: '브라우저에서는 포지션을 청산할 수 없습니다 (앱에서만 가능)' };
  }
  try {
    return await AppShell.binanceClosePosition(input);
  } catch (e) {
    return { ok: false, error: errText(e) };
  }
}

export async function autoTradeStart(
  config: unknown,
  plans: unknown,
  exitSignals: unknown = [],
  exchange: Exchange = 'bitget',
): Promise<AutoTradeNativeStatus | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.autoTradeStart({
      config: JSON.stringify(config),
      plans: JSON.stringify(plans),
      exitSignals: JSON.stringify(exitSignals),
      exchange,
    });
  } catch (e) {
    return { running: false, exchange, error: errText(e) };
  }
}

export async function autoTradeStop(exchange: Exchange = 'bitget'): Promise<AutoTradeNativeStatus | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.autoTradeStop({ exchange });
  } catch (e) {
    return { running: false, exchange, error: errText(e) };
  }
}

export async function autoTradeSync(
  config: unknown,
  plans: unknown,
  exitSignals: unknown = [],
  exchange: Exchange = 'bitget',
): Promise<AutoTradeNativeStatus | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.autoTradeSync({
      config: JSON.stringify(config),
      plans: JSON.stringify(plans),
      exitSignals: JSON.stringify(exitSignals),
      exchange,
    });
  } catch (e) {
    return { running: false, exchange, error: errText(e) };
  }
}

export async function autoTradeStatus(exchange: Exchange = 'bitget'): Promise<AutoTradeNativeStatus | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.autoTradeStatus({ exchange });
  } catch {
    return null;
  }
}

/** 1일 손실 한도 초기화 — 네이티브가 계좌를 새로 조회해 기준선을 다시 잡는다(웹에서 잔고를 넘기지 않는다). */
export async function autoTradeResetDailyLimit(
  exchange: Exchange = 'bitget',
): Promise<(AutoTradeNativeStatus & { ok: boolean; dayStartEquity?: number; stale?: boolean }) | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.autoTradeResetDailyLimit({ exchange });
  } catch (e) {
    return { running: false, ok: false, error: errText(e) };
  }
}

export async function onAutoTradeEvent(
  listener: (state: AutoTradeNativeStatus) => void,
): Promise<{ remove: () => Promise<void> } | null> {
  if (!isNativeApp()) return null;
  try {
    return await AppShell.addListener('autoTradeEvent', listener);
  } catch {
    return null;
  }
}

/**
 * 🔔 백그라운드 알림 브리지 (v1.5.8+)
 *  · 웹에서는 supported:false 로 조용히 끝난다(웹 폴백 감시는 alertBridge 가 맡는다).
 *  · v1.5.7 이하 APK 는 메서드가 없어 호출이 거절된다 → supported:false.
 */
export async function AppShellAlertsSync(payload: {
  alerts: string;
  settings: string;
  macro: string;
  target: string;
  refreshSec: number;
  master: boolean;
}): Promise<AlertServiceStatus> {
  if (!isNativeApp()) return { running: false, supported: false };
  try {
    return { supported: true, ...(await AppShell.alertsSync(payload)) };
  } catch (e) {
    return { running: false, supported: false, error: errText(e) };
  }
}

export async function AppShellAlertStatus(): Promise<AlertServiceStatus> {
  if (!isNativeApp()) return { running: false, supported: false };
  try {
    return { supported: true, ...(await AppShell.alertStatus()) };
  } catch (e) {
    return { running: false, supported: false, error: errText(e) };
  }
}

export async function AppShellAlertsStop(): Promise<AlertServiceStatus> {
  if (!isNativeApp()) return { running: false, supported: false };
  try {
    return { supported: true, ...(await AppShell.alertsStop()) };
  } catch (e) {
    return { running: false, supported: false, error: errText(e) };
  }
}

export async function AppShellAlertTest(kind?: string): Promise<{ shown: boolean; channel?: string }> {
  if (!isNativeApp()) return { shown: false };
  try {
    return await AppShell.alertTest({ kind });
  } catch {
    return { shown: false };
  }
}

function errText(e: unknown): string {
  if (e && typeof e === 'object' && 'message' in e) return String((e as { message?: unknown }).message ?? e);
  return String(e);
}
