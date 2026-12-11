package com.hw3238.bitgetscanner;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 비트겟 USDT-M Futures REST 클라이언트 (네이티브 전용).
 *
 * 웹뷰는 CORS·Secret 노출 문제로 Private API를 직접 부를 수 없다. 그래서 서명과 주문은
 * 여기(안드로이드)에서만 일어나고, 웹에는 마스킹된 상태·잔고·포지션·주문 결과만 돌려준다.
 *
 * ## 두 가지 계정 모드 (v1.5.1)
 * 비트겟 계정은 **클래식(Classic, v2)** 과 **통합(UTA, v3)** 두 갈래다. 서명 규격
 * (HMAC-SHA256 + Base64, `timestamp + METHOD + requestPath(+query) + body`)과 모의투자
 * 헤더(`paptrading: 1`)는 같고, 경로·필드 이름·에러 코드만 다르다.
 *
 *  · `GET /api/v3/account/settings` → `00000` 이면 **UTA(v3)**
 *  · 같은 호출이 `40084` → **Classic(v2)**
 *  · v2 엔드포인트가 `40085` → **UTA(v3)** 로 자동 전환(안전 폴백)
 *
 * 계정 종류는 API Key 별로 한 번 판별해 캐시하고, 40084/40085 를 만나면 즉시 뒤집어
 * **같은 요청을 한 번 더** 보낸다. 사용자는 모드 차이를 신경 쓰지 않아도 된다.
 *
 * v2 → v3 필드 차이(주문):
 *   size → qty, productType → category("USDT-FUTURES"),
 *   presetStopSurplusPrice → takeProfit, presetStopLossPrice → stopLoss,
 *   tradeSide(open/close) → posSide(long/short), marginMode crossed/isolated, clientOid ≤32자
 *
 * `src/lib/bitgetSign.ts`(서명)와 `src/lib/bitgetUta.ts`(계정 판별·v3 변환)는 이 파일의
 * 참조 구현이고, `scripts/autotrade-check.ts`가 같은 입력 → 같은 페이로드를 고정한다.
 */
public final class BitgetApi {

    public static final String BASE = "https://api.bitget.com";
    public static final String PRODUCT = "USDT-FUTURES";
    public static final String MARGIN_COIN = "USDT";

    /** 계정 종류 */
    public static final String MODE_UTA = "uta";
    public static final String MODE_CLASSIC = "classic";
    /** v2 호출이 통합 계정에서 돌아오는 코드 — UTA 힌트 */
    public static final String ERR_UTA_MODE = "40085";
    /** v3 호출이 클래식 계정에서 돌아오는 코드 — Classic 힌트 */
    public static final String ERR_CLASSIC_MODE = "40084";
    /** 가격이 호가 단위(tick)의 배수가 아님 — TP/SL 소수 꼬리가 원인 */
    public static final String ERR_PRICE_STEP = "45115";
    /** v3 에서 같은 의미로 돌아오는 코드 */
    public static final String ERR_PRICE_STEP_V3 = "25244";
    /** 같은 clientOid 로 이미 접수된 주문 — 재시도하면 중복이 되므로 성공으로 본다 */
    public static final String ERR_DUPLICATE_OID = "25212";
    /** 앱이 주문 전에 스스로 막은 경우(거래소 오류가 아님) — 코드 앞자리로 구분한다 */
    public static final String GUARD_PREFIX = "guard:";
    public static final String GUARD_SIZE = "guard:size";
    public static final String GUARD_TP = "guard:tp";

    private static final long SETTINGS_TTL_MS = 5 * 60_000L;
    /** 계약 호가·수량 단위 캐시 — 45115/수량 배수 보정용 */
    private static final long LIMITS_TTL_MS = 30 * 60_000L;
    /** 계약 조회 실패는 60초 동안 기억해 매 주기 공개 API 를 두드리지 않는다 */
    private static final long LIMITS_FAIL_TTL_MS = 60_000L;
    /** 주문 직전 마지막 체결가 캐시 — TP/SL 방향 검사에 쓴다 */
    private static final long QUOTE_TTL_MS = 5_000L;

    private BitgetApi() {}

    /** 서명에 쓰는 키 묶음 — 메모리에만 잠깐 존재한다. */
    public static final class Keys {
        public final String apiKey;
        public final String secret;
        public final String passphrase;
        public final boolean demo;

        public Keys(String apiKey, String secret, String passphrase, boolean demo) {
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.secret = secret == null ? "" : secret.trim();
            this.passphrase = passphrase == null ? "" : passphrase.trim();
            this.demo = demo;
        }

        public boolean complete() {
            return !apiKey.isEmpty() && !secret.isEmpty() && !passphrase.isEmpty();
        }

        /** 캐시 키 — 키 원문을 남기지 않도록 해시로 만든다. */
        String cacheKey() {
            return (apiKey + "|" + (demo ? "demo" : "live")).hashCode() + "";
        }
    }

    /** 계정 판별 캐시 — 모드 · 계정 설정(holdMode·종목별 마진 모드) */
    private static final class AccountCache {
        String mode = "";
        long settingsAt = 0L;
        String holdMode = "";
        final Map<String, String> marginModes = new HashMap<>();
    }

    private static final ConcurrentHashMap<String, AccountCache> CACHE = new ConcurrentHashMap<>();

    /** 종목 호가·수량 단위 캐시 — 45115·수량 배수·최소금액 보정용. 프로세스 수명 동안 유지. */
    private static final ConcurrentHashMap<String, ContractLimits> LIMITS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> LIMITS_FAILED_AT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, double[]> QUOTE = new ConcurrentHashMap<>();
    /** 조기 손절용 마감 캔들 캐시(60초) — 종목·주기별 */
    private static final ConcurrentHashMap<String, Object[]> CANDLE_CACHE = new ConcurrentHashMap<>();
    private static final long CANDLE_TTL_MS = 60_000L;
    /**
     * 통합계정(v3) 전략 주문 원본 캐시 — 한 주기에 여러 종목을 보므로 한 번의 HTTP 로 합친다(v1.7.1).
     * 짧게만(2초) 기억해 방금 건 본절 SL 이 다음 조회에서 바로 보이게 한다.
     */
    private static final ConcurrentHashMap<String, Object[]> UTA_TPSL_CACHE = new ConcurrentHashMap<>();
    private static final long UTA_TPSL_TTL_MS = 2_000L;

    private static AccountCache cache(Keys keys) {
        String id = keys == null ? "-" : keys.cacheKey();
        AccountCache c = CACHE.get(id);
        if (c == null) {
            c = new AccountCache();
            CACHE.put(id, c);
        }
        return c;
    }

    /** API 키를 새로 저장·삭제하면 판별 결과를 버린다. */
    public static void forgetAccountMode() {
        CACHE.clear();
        UTA_TPSL_CACHE.clear();
    }

    /** 지금까지 판별된 계정 종류 — 네트워크 호출 없음. 아직 모르면 "unknown". */
    public static String knownMode(Keys keys) {
        if (keys == null) return "unknown";
        String mode = cache(keys).mode;
        return mode == null || mode.isEmpty() ? "unknown" : mode;
    }

    /** 비트겟이 돌려준 오류(code/message). */
    public static class ApiException extends Exception {
        public final String code;
        /** 주문 실패 전에 COTA가 스스로 했던 보정 — 화면·로그에 `자동 보정:` 으로 남긴다(v1.5.5) */
        public final java.util.List<String> recovery = new java.util.ArrayList<>();

        public ApiException(String code, String message) {
            super(message == null || message.isEmpty() ? "비트겟 오류 " + code : message);
            this.code = code;
        }

        /**
         * 사용자가 바로 알아들을 수 있는 문장 — **한글이 먼저**, 원문 코드는 뒤에(괄호).
         * 코드 표는 `BitgetErrors` 가 갖고 있고 웹(`src/lib/bitgetErrors.ts`)과 같다.
         */
        public String friendly() {
            return BitgetErrors.format(code, getMessage());
        }

        /** 종목 자체를 쓸 수 없음(상장폐지·거래 제한) — 감시 목록에서 빼야 한다 */
        public boolean symbolGone() {
            return BitgetErrors.isSymbolGone(code, getMessage());
        }

        /** 자동 복구 기록을 덧붙인다(중복 없이) */
        public ApiException recovered(String action) {
            if (action != null && !action.isEmpty() && !recovery.contains(action)) recovery.add(action);
            return this;
        }
    }

    /* ------------------------------------------------------------------ *
     * 서명
     * ------------------------------------------------------------------ */

    public static String sign(String secret, String prehash) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.encodeToString(mac.doFinal(prehash.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    public static String prehash(String timestamp, String method, String requestPath, String body) {
        return timestamp + method.toUpperCase() + requestPath + (body == null ? "" : body);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    /* ------------------------------------------------------------------ *
     * HTTP
     * ------------------------------------------------------------------ */

    /** Private 요청 — body 가 null 이면 GET/POST without body. 429 는 한 번 백오프 후 재시도. */
    public static Object request(Keys keys, String method, String path, JSONObject body) throws Exception {
        try {
            return requestOnce(keys, method, path, body);
        } catch (ApiException e) {
            if (!isRateLimited(e.code) || !"GET".equalsIgnoreCase(method)) throw e;
            Thread.sleep(600L);
            return requestOnce(keys, method, path, body);
        }
    }

    /** 비트겟 요청 한도 오류(HTTP 429 · 40034 · 25004) */
    static boolean isRateLimited(String code) {
        return "429".equals(code) || "40034".equals(code) || "25004".equals(code) || "30007".equals(code);
    }

    private static Object requestOnce(Keys keys, String method, String path, JSONObject body) throws Exception {
        if (keys == null || !keys.complete()) throw new ApiException("no-keys", "API 키가 연결되지 않았습니다.");
        String timestamp = String.valueOf(System.currentTimeMillis());
        String bodyText = body == null ? "" : body.toString();
        String signature = sign(keys.secret, prehash(timestamp, method, path, bodyText));

        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("ACCESS-KEY", keys.apiKey);
        conn.setRequestProperty("ACCESS-SIGN", signature);
        conn.setRequestProperty("ACCESS-TIMESTAMP", timestamp);
        conn.setRequestProperty("ACCESS-PASSPHRASE", keys.passphrase);
        conn.setRequestProperty("locale", "ko-KR");
        conn.setRequestProperty("User-Agent", "COTA-Android");
        // 모의투자(Demo)는 v2·v3 모두 같은 헤더를 쓴다.
        if (keys.demo) conn.setRequestProperty("paptrading", "1");
        if (body != null) {
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bodyText.getBytes(StandardCharsets.UTF_8));
            }
        }

        int status = conn.getResponseCode();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream(),
                        StandardCharsets.UTF_8))) {
            if (reader != null) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
            }
        } finally {
            conn.disconnect();
        }

        String text = sb.toString();
        JSONObject res;
        try {
            res = new JSONObject(text);
        } catch (Exception e) {
            throw new ApiException("http-" + status, "비트겟 응답을 읽을 수 없습니다 (HTTP " + status + ")");
        }
        String code = res.optString("code", "");
        if (!"00000".equals(code)) {
            throw new ApiException(code, res.optString("msg", ""));
        }
        return res.opt("data");
    }

    /** Public 요청 — 서명 없이(가격·캔들). 429 는 2회까지 백오프 재시도. */
    public static Object publicGet(String path) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return publicGetOnce(path);
            } catch (ApiException e) {
                if (!isRateLimited(e.code) || attempt >= 2) throw e;
                Thread.sleep(400L * (attempt + 1));
            } catch (Exception e) {
                if (attempt >= 1) throw e;
                Thread.sleep(300L);
            }
        }
    }

    private static Object publicGetOnce(String path) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "COTA-Android");
        int status = conn.getResponseCode();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream(),
                        StandardCharsets.UTF_8))) {
            if (reader != null) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
            }
        } finally {
            conn.disconnect();
        }
        JSONObject res = new JSONObject(sb.toString());
        String code = res.optString("code", "");
        if (!"00000".equals(code)) throw new ApiException(code, res.optString("msg", ""));
        return res.opt("data");
    }

    /* ------------------------------------------------------------------ *
     * 계정 모드 판별
     * ------------------------------------------------------------------ */

    /**
     * 계정 종류 판별(캐시 사용).
     *  1) v3 settings 성공 → UTA
     *  2) v3 settings 40084 → Classic
     *  3) 그 밖의 오류(권한·키 오류 포함) — v2 계좌를 한 번 찔러 본다:
     *     v2 성공 → Classic · v2 가 40085 → UTA · 둘 다 실패하면 v3 오류를 그대로 올린다.
     *     (계정 종류에 따라 한쪽 API 만 키를 거절하는 사례가 있어, 한 신호만으로 단정하지 않는다)
     */
    public static String accountMode(Keys keys) throws Exception {
        String cached = knownMode(keys);
        if (!"unknown".equals(cached)) return cached;

        try {
            request(keys, "GET", "/api/v3/account/settings", null);
            cache(keys).mode = MODE_UTA;
            return MODE_UTA;
        } catch (ApiException e) {
            if (ERR_CLASSIC_MODE.equals(e.code)) {
                cache(keys).mode = MODE_CLASSIC;
                return MODE_CLASSIC;
            }
            try {
                request(keys, "GET", "/api/v2/mix/account/accounts?productType=" + PRODUCT, null);
                cache(keys).mode = MODE_CLASSIC;
                return MODE_CLASSIC;
            } catch (ApiException probe) {
                if (ERR_UTA_MODE.equals(probe.code)) {
                    cache(keys).mode = MODE_UTA;
                    return MODE_UTA;
                }
                throw e;
            }
        }
    }

    private static void switchMode(Keys keys, String mode) {
        AccountCache c = cache(keys);
        c.mode = mode;
        c.settingsAt = 0L;
        c.holdMode = "";
        c.marginModes.clear();
        UTA_TPSL_CACHE.remove(keys.cacheKey());
    }

    /** v3 계정 설정(holdMode·종목별 마진 모드) — 5분 캐시 */
    private static JSONObject settings(Keys keys) throws Exception {
        AccountCache c = cache(keys);
        long now = System.currentTimeMillis();
        if (c.settingsAt > 0 && now - c.settingsAt < SETTINGS_TTL_MS && !c.holdMode.isEmpty()) {
            JSONObject cached = new JSONObject();
            cached.put("holdMode", c.holdMode);
            return cached;
        }
        Object data = request(keys, "GET", "/api/v3/account/settings", null);
        JSONObject settings = data instanceof JSONObject ? (JSONObject) data : new JSONObject();
        c.holdMode = settings.optString("holdMode", "");
        c.marginModes.clear();
        JSONArray list = settings.optJSONArray("symbolConfigList");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) continue;
                String category = row.optString("category", "");
                if (!category.isEmpty() && !PRODUCT.equalsIgnoreCase(category)) continue;
                String symbol = row.optString("symbol", "").toUpperCase(Locale.ROOT);
                if (symbol.isEmpty()) continue;
                c.marginModes.put(symbol, normalizeMarginMode(row.optString("marginMode", "")));
            }
        }
        c.settingsAt = now;
        return settings;
    }

    /** 종목의 마진 모드 — UTA 기본값은 교차(crossed) */
    private static String symbolMarginMode(Keys keys, String symbol) {
        String mode = cache(keys).marginModes.get(symbol == null ? "" : symbol.toUpperCase(Locale.ROOT));
        return mode == null || mode.isEmpty() ? "crossed" : mode;
    }

    public static String normalizeMarginMode(String raw) {
        return "isolated".equalsIgnoreCase(raw == null ? "" : raw.trim()) ? "isolated" : "crossed";
    }

    /* ------------------------------------------------------------------ *
     * 계정 · 포지션
     * ------------------------------------------------------------------ */

    /** USDT-M 계좌 — equity(총자산) · available(주문 가능) · unrealizedPL */
    public static JSONObject accounts(Keys keys) throws Exception {
        String mode = accountMode(keys);
        if (MODE_UTA.equals(mode)) {
            try {
                return accountsUta(keys);
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_CLASSIC);
                return accountsClassic(keys);
            }
        }
        try {
            return accountsClassic(keys);
        } catch (ApiException e) {
            if (!ERR_UTA_MODE.equals(e.code)) throw e;
            switchMode(keys, MODE_UTA);
            return accountsUta(keys);
        }
    }

    /** v2(클래식) 잔고 */
    private static JSONObject accountsClassic(Keys keys) throws Exception {
        Object data = request(keys, "GET", "/api/v2/mix/account/accounts?productType=" + PRODUCT, null);
        JSONObject out = new JSONObject();
        if (data instanceof JSONArray) {
            JSONArray arr = (JSONArray) data;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject acc = arr.optJSONObject(i);
                if (acc == null) continue;
                if (!MARGIN_COIN.equalsIgnoreCase(acc.optString("marginCoin", ""))) continue;
                out.put("equity", number(acc, "equity", "usdtEquity"));
                out.put("available", number(acc, "available", "crossedMaxAvailable"));
                out.put("unrealizedPL", number(acc, "unrealizedPL", "unrealizedPL"));
                out.put("marginCoin", MARGIN_COIN);
                out.put("accountMode", MODE_CLASSIC);
                return out;
            }
        }
        out.put("equity", 0);
        out.put("available", 0);
        out.put("unrealizedPL", 0);
        out.put("accountMode", MODE_CLASSIC);
        return out;
    }

    /**
     * v3(통합) 잔고 — `usdtEquity` · `usdtUnrealisedPnl`, 자산 목록의 USDT 행에서
     * `equity`/`available`(없으면 `effEquity`)을 읽는다.
     */
    private static JSONObject accountsUta(Keys keys) throws Exception {
        Object data = request(keys, "GET", "/api/v3/account/assets", null);
        JSONObject out = new JSONObject();
        double equity = 0;
        double available = -1;
        double unrealized = 0;
        if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            unrealized = num(d.optString("usdtUnrealisedPnl", ""));
            if (unrealized == 0) unrealized = num(d.optString("unrealisedPnl", ""));
            double usdtEquity = num(d.optString("usdtEquity", ""));
            JSONArray assets = d.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject row = assets.optJSONObject(i);
                    if (row == null) continue;
                    if (!MARGIN_COIN.equalsIgnoreCase(row.optString("coin", ""))) continue;
                    double rowEquity = num(row.optString("equity", ""));
                    if (rowEquity > 0) equity = rowEquity;
                    if (row.has("available")) available = num(row.optString("available", ""));
                    break;
                }
            }
            if (equity <= 0) equity = usdtEquity;
            if (equity <= 0) equity = num(d.optString("accountEquity", ""));
            if (available < 0) available = num(d.optString("effEquity", ""));
        }
        out.put("equity", equity);
        out.put("available", available < 0 ? 0 : available);
        out.put("unrealizedPL", unrealized);
        out.put("marginCoin", MARGIN_COIN);
        out.put("accountMode", MODE_UTA);
        return out;
    }

    /** 포지션 모드(one_way_mode / hedge_mode) */
    public static String holdMode(Keys keys, String symbol) throws Exception {
        String mode = accountMode(keys);
        if (MODE_UTA.equals(mode)) {
            try {
                JSONObject settings = settings(keys);
                String hold = settings.optString("holdMode", "");
                return hold.isEmpty() ? "one_way_mode" : hold;
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_CLASSIC);
                return holdModeClassic(keys, symbol);
            }
        }
        try {
            return holdModeClassic(keys, symbol);
        } catch (ApiException e) {
            if (!ERR_UTA_MODE.equals(e.code)) throw e;
            switchMode(keys, MODE_UTA);
            JSONObject settings = settings(keys);
            String hold = settings.optString("holdMode", "");
            return hold.isEmpty() ? "one_way_mode" : hold;
        }
    }

    private static String holdModeClassic(Keys keys, String symbol) throws Exception {
        String path = "/api/v2/mix/account/account?symbol=" + encode(symbol)
                + "&productType=" + PRODUCT + "&marginCoin=" + MARGIN_COIN;
        Object data = request(keys, "GET", path, null);
        if (data instanceof JSONObject) {
            JSONObject acc = (JSONObject) data;
            String mode = acc.optString("posMode", acc.optString("holdMode", ""));
            if (!mode.isEmpty()) return mode;
        }
        return "one_way_mode";
    }

    /** 보유 포지션(수량 0 제외) — v2·v3 응답을 같은 모양으로 돌려준다 */
    public static JSONArray positions(Keys keys) throws Exception {
        String mode = accountMode(keys);
        if (MODE_UTA.equals(mode)) {
            try {
                return withPendingTpsl(keys, positionsUta(keys));
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_CLASSIC);
                return withPendingTpsl(keys, positionsClassic(keys));
            }
        }
        try {
            return withPendingTpsl(keys, positionsClassic(keys));
        } catch (ApiException e) {
            if (!ERR_UTA_MODE.equals(e.code)) throw e;
            switchMode(keys, MODE_UTA);
            return withPendingTpsl(keys, positionsUta(keys));
        }
    }

    /**
     * 🛡 대기 중인 TP/SL 계획 주문의 **트리거 가격**을 포지션 행에 채운다 (v1.7.0).
     *  · 비트겟은 포지션 응답의 `presetStopLossPrice`·`presetStopSurplusPrice` 가 0 인 경우가 많다
     *    (TP/SL 을 `place-tpsl-order` 계획 주문으로 따로 걸었을 때). 그래서 관제탑이 "SL/TP 없음"으로
     *    잘못 보여 주던 문제를, `orders-plan-pending` 의 실제 트리거로 메운다(가짜 값 없음).
     *  · 계획 주문 조회가 실패해도 포지션 자체는 그대로 돌려준다(값이 0 이면 화면이 '미설정'으로 표시).
     *  · 매칭·우선순위 규칙은 `PositionOrders.mergePending`(순수 계산 → javac 단위 검증)에 있다.
     */
    private static JSONArray withPendingTpsl(Keys keys, JSONArray rows) {
        if (rows == null) return new JSONArray();
        if (rows.length() == 0) return rows;
        java.util.Map<String, java.util.List<PositionOrders.Plan>> cache = new java.util.HashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String symbol = row.optString("symbol", "");
            String holdSide = row.optString("holdSide", "");
            java.util.List<PositionOrders.Plan> plans;
            if (cache.containsKey(symbol)) {
                plans = cache.get(symbol);
            } else {
                plans = new java.util.ArrayList<>();
                try {
                    JSONArray raw = pendingTpslOrders(keys, symbol);
                    for (int j = 0; j < raw.length(); j++) {
                        JSONObject plan = raw.optJSONObject(j);
                        if (plan == null) continue;
                        plans.add(new PositionOrders.Plan(
                                plan.optString("planType", ""),
                                plan.optString("posSide", plan.optString("holdSide", "")),
                                num(plan.optString("triggerPrice", "0")),
                                plan.optString("orderId", plan.optString("clientOid", ""))));
                    }
                } catch (Exception ignored) {
                    /* 조회 실패 — 포지션 preset 값만 쓴다 */
                }
                cache.put(symbol, plans);
            }
            PositionOrders.Tpsl tpsl = PositionOrders.mergePending(
                    num(row.optString("presetStopLossPrice", "0")),
                    num(row.optString("presetStopSurplusPrice", "0")),
                    plans,
                    holdSide);
            try {
                if (tpsl.stopLoss > 0) row.put("presetStopLossPrice", tpsl.stopLoss);
                if (tpsl.takeProfit > 0) row.put("presetStopSurplusPrice", tpsl.takeProfit);
                if (!tpsl.stopLossId.isEmpty()) row.put("stopLossPlanId", tpsl.stopLossId);
                if (!tpsl.takeProfitId.isEmpty()) row.put("takeProfitPlanId", tpsl.takeProfitId);
            } catch (org.json.JSONException ignored) {
                /* 값 하나를 못 넣어도 나머지 포지션 정보는 그대로 돌려준다 */
            }
        }
        return rows;
    }

    private static JSONArray positionsClassic(Keys keys) throws Exception {
        Object data = request(
                keys,
                "GET",
                "/api/v2/mix/position/all-position?productType=" + PRODUCT + "&marginCoin=" + MARGIN_COIN,
                null);
        JSONArray out = new JSONArray();
        if (data instanceof JSONArray) {
            JSONArray arr = (JSONArray) data;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) continue;
                double total = num(p.optString("total", "0"));
                if (Math.abs(total) <= 0) continue;
                JSONObject row = new JSONObject();
                row.put("symbol", p.optString("symbol"));
                row.put("holdSide", p.optString("holdSide"));
                row.put("total", total);
                row.put("openPriceAvg", num(p.optString("openPriceAvg", p.optString("averageOpenPrice", "0"))));
                row.put("markPrice", num(p.optString("markPrice", "0")));
                row.put("unrealizedPL", num(p.optString("unrealizedPL", "0")));
                row.put("leverage", num(p.optString("leverage", "0")));
                row.put("marginSize", num(p.optString("marginSize", "0")));
                row.put("liquidationPrice", num(p.optString("liquidationPrice", "0")));
                row.put("presetStopSurplusPrice", num(p.optString("presetStopSurplusPrice", "0")));
                row.put("presetStopLossPrice", num(p.optString("presetStopLossPrice", "0")));
                row.put("ctime", (long) num(p.optString("cTime", "0")));
                out.put(row);
            }
        }
        return out;
    }

    /**
     * v3(통합) 포지션 — `data.list[]` (없으면 null).
     * `posSide`·`total`·`avgPrice`·`unrealisedPnl`·`positionBalance`·`createdTime` 을 v2 이름으로 옮긴다.
     */
    private static JSONArray positionsUta(Keys keys) throws Exception {
        Object data = request(
                keys,
                "GET",
                "/api/v3/position/current-position?category=" + PRODUCT,
                null);
        JSONArray out = new JSONArray();
        if (!(data instanceof JSONObject)) return out;
        JSONArray arr = ((JSONObject) data).optJSONArray("list");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            double total = num(p.optString("total", "0"));
            if (Math.abs(total) <= 0) continue;
            JSONObject row = new JSONObject();
            row.put("symbol", p.optString("symbol"));
            row.put("holdSide", p.optString("posSide", p.optString("holdSide", "")));
            row.put("total", total);
            row.put("openPriceAvg", num(p.optString("avgPrice", p.optString("openPriceAvg", "0"))));
            row.put("markPrice", num(p.optString("markPrice", "0")));
            row.put("unrealizedPL", num(p.optString("unrealisedPnl", p.optString("unrealizedPnl", "0"))));
            row.put("leverage", num(p.optString("leverage", "0")));
            row.put("marginSize", num(p.optString("positionBalance", p.optString("marginSize", "0"))));
            row.put("liquidationPrice", num(p.optString("liquidationPrice", "0")));
            row.put("presetStopSurplusPrice", num(p.optString("presetStopSurplusPrice", "0")));
            row.put("presetStopLossPrice", num(p.optString("presetStopLossPrice", "0")));
            row.put("ctime", (long) num(p.optString("createdTime", p.optString("ctime", "0"))));
            out.put(row);
        }
        return out;
    }

    /* ------------------------------------------------------------------ *
     * 주문
     * ------------------------------------------------------------------ */

    /** 레버리지 설정 — 이미 같은 값이면 거래소가 오류를 주므로 실패는 무시하고 주문으로 넘어간다. */
    public static void setLeverage(Keys keys, String symbol, String leverage, String holdSide) {
        try {
            String mode = accountMode(keys);
            if (MODE_UTA.equals(mode)) {
                try {
                    request(keys, "POST", "/api/v3/account/set-leverage", leverageBodyV3(keys, symbol, leverage, holdSide));
                } catch (ApiException e) {
                    if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                    switchMode(keys, MODE_CLASSIC);
                    request(keys, "POST", "/api/v2/mix/account/set-leverage", leverageBodyV2(symbol, leverage, holdSide));
                }
                return;
            }
            try {
                request(keys, "POST", "/api/v2/mix/account/set-leverage", leverageBodyV2(symbol, leverage, holdSide));
            } catch (ApiException e) {
                if (!ERR_UTA_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_UTA);
                request(keys, "POST", "/api/v3/account/set-leverage", leverageBodyV3(keys, symbol, leverage, holdSide));
            }
        } catch (Exception ignored) {
            /* 이미 설정된 레버리지·모드 차이 — 주문 결과로 판정한다 */
        }
    }

    private static JSONObject leverageBodyV2(String symbol, String leverage, String holdSide) {
        JSONObject body = new JSONObject();
        try {
            body.put("symbol", symbol);
            body.put("productType", PRODUCT);
            body.put("marginCoin", MARGIN_COIN);
            body.put("leverage", leverage);
            if (holdSide != null && !holdSide.isEmpty()) body.put("holdSide", holdSide);
        } catch (Exception ignored) {}
        return body;
    }

    private static JSONObject leverageBodyV3(Keys keys, String symbol, String leverage, String holdSide) {
        JSONObject body = new JSONObject();
        try {
            body.put("category", PRODUCT);
            body.put("symbol", symbol);
            body.put("leverage", leverage);
            body.put("marginMode", symbolMarginMode(keys, symbol));
            if (holdSide != null && !holdSide.isEmpty()) {
                body.put("posSide", holdSide);
                // 두 방향 동일 레버리지 — 방향별 설정에서도 같은 값이 되게 한다.
                body.put("longLeverage", leverage);
                body.put("shortLeverage", leverage);
            }
        } catch (Exception ignored) {}
        return body;
    }

    /** 가용 증거금의 몇 %까지 쓸 수 있는가 — 수수료·슬리피지 여유(웹 `AVAILABLE_MARGIN_RATIO` 와 같다) */
    public static final double AVAILABLE_MARGIN_RATIO = 0.95;
    /** 자동 보정 재시도 횟수 — 같은 실패를 반복하지 않도록 2회까지만 */
    private static final int ORDER_ATTEMPTS = 3;

    /**
     * 주문 — 정규형(v2 모양) 파라미터를 계정 모드에 맞춰 조립해 보낸다.
     *
     *  1) `prepareOrder` 가 **보내기 전에** 호가 배수(TP/SL·지정가)와 수량 단위(volumePlace 내림),
     *     최소 주문 금액·TP/SL 방향을 계약 스펙으로 맞춘다 — 45115/43006/25585 류를 미리 막는다.
     *  2) 실패하면 **사용자에게 묻지 않고** 원인별로 스스로 고쳐 최대 2번 더 보낸다(v1.5.5):
     *     호가·계약 단위(45115/40808/40762) → 계약 재조회 후 보정,
     *     포지션 모드(40774) → posSide 유무를 뒤집어 재주문,
     *     증거금 부족(43012/40754) → 가용 잔고의 95%로 수량 축소,
     *     TP/SL 방향(25585~25592/40812) → 안전 여유를 두고 다시 맞춤,
     *     계정 종류(40084/40085)·일시 오류(25003/40908) → 모드 전환·잠깐 대기 후 재시도.
     *  3) 같은 clientOid(25212)는 이미 접수된 주문이다 — 중복으로 보내지 않고 성공으로 돌려준다.
     *  4) 실패하면 `ApiException.friendly()` 가 **한글 사유**를 돌려주고, `recovery` 에 자동 보정 기록이 남는다.
     * 성공 시 orderId/clientOid (+ `recovery`: 자동 보정 목록).
     */
    public static JSONObject placeOrder(Keys keys, JSONObject params) throws Exception {
        if (params == null) throw new ApiException("params", "주문 파라미터가 없습니다.");
        JSONObject current = prepareOrder(keys, params);
        java.util.List<String> recovery = new java.util.ArrayList<>();
        ApiException last = null;
        for (int attempt = 0; attempt < ORDER_ATTEMPTS; attempt++) {
            try {
                JSONObject res = sendOrder(keys, current);
                if (!recovery.isEmpty()) res.put("recovery", new JSONArray(recovery));
                return res;
            } catch (ApiException e) {
                if (ERR_DUPLICATE_OID.equals(e.code)) {
                    JSONObject dup = duplicateResult(keys, current);
                    // 중복 접수도 성공으로 본다 — 앞선 시도에서 COTA가 고친 내용을 함께 남긴다.
                    if (!recovery.isEmpty()) dup.put("recovery", new JSONArray(recovery));
                    return dup;
                }
                last = e;
                if (attempt >= ORDER_ATTEMPTS - 1) break;
                JSONObject fixed = recover(keys, current, e, recovery);
                if (fixed == null) break;
                current = fixed;
                // 보정한 파라미터도 다시 검사한다(최소 금액·TP/SL 방향).
                try {
                    current = prepareOrder(keys, current);
                } catch (ApiException guard) {
                    // 보정 후 수량이 최소 단위 미만이 됐다 — 거래소에 보내지 않고 그 사유로 끝낸다.
                    for (String r : recovery) guard.recovered(r);
                    throw guard;
                }
            }
        }
        if (last != null) {
            for (String r : recovery) last.recovered(r);
            throw last;
        }
        throw new ApiException("order", "주문에 실패했습니다.");
    }

    /**
     * 실패 원인별 자동 보정 — 보정한 파라미터를 돌려주고, `recovery` 에 사람이 읽을 기록을 남긴다.
     * 고칠 수 없는 실패(최소 금액 미달·키 권한·종목 폐지)면 null 을 돌려주고 원래 오류를 올린다.
     */
    private static JSONObject recover(
            Keys keys, JSONObject params, ApiException e, java.util.List<String> recovery) {
        String code = e.code == null ? "" : e.code;
        String msg = e.getMessage();
        String symbol = params.optString("symbol", "");
        try {
            /* 1) 호가 단위·계약 수량 단위 — 계약 정보를 새로 읽어 다시 맞춘다 */
            if (BitgetErrors.isPriceTick(code, msg) || BitgetErrors.isSize(code, msg)) {
                forgetContract(symbol);
                ContractLimits lim = contractLimits(symbol);
                if (lim == null) return null;
                JSONObject fixed = new JSONObject(params.toString());
                boolean changed = false;
                for (String key : new String[]{"presetStopSurplusPrice", "presetStopLossPrice", "price"}) {
                    String raw = fixed.optString(key, "");
                    if (raw.isEmpty()) continue;
                    double value = num(raw);
                    if (!(value > 0)) continue;
                    String exact = roundToTick(value, lim.pricePlace, lim.priceEndStep);
                    if (!exact.isEmpty() && !exact.equals(raw)) {
                        fixed.put(key, exact);
                        changed = true;
                    }
                }
                double qty = num(fixed.optString("size", ""));
                if (qty > 0) {
                    String floored = floorToStep(qty, lim.volumePlace, lim.sizeMultiplier);
                    if (!floored.isEmpty() && !floored.equals(fixed.optString("size", ""))) {
                        fixed.put("size", floored);
                        changed = true;
                    }
                }
                if (!changed) return null;
                recovery.add(BitgetErrors.isPriceTick(code, msg) ? "호가 단위 보정" : "계약 수량 단위 재계산");
                return fixed;
            }

            /* 2) 포지션 모드(단방향 ↔ 양방향) — posSide 유무를 뒤집어 다시 주문한다 */
            if (BitgetErrors.isPositionMode(code, msg)) {
                forgetSettings(keys);
                JSONObject fixed = new JSONObject(params.toString());
                String declared = fixed.optString("posMode", "");
                boolean toHedge = !"hedge_mode".equals(declared);
                if (toHedge) {
                    // 양방향: side + posSide(long/short) + (v2) tradeSide=open
                    boolean buy = "buy".equalsIgnoreCase(fixed.optString("side", "buy"));
                    boolean closing = "close".equalsIgnoreCase(fixed.optString("tradeSide", ""));
                    fixed.put("posMode", "hedge_mode");
                    fixed.put("posSide", closing ? (buy ? "short" : "long") : (buy ? "long" : "short"));
                    fixed.put("tradeSide", closing ? "close" : "open");
                } else {
                    // 단방향: posSide·tradeSide 를 보내지 않는다(v2 규칙)
                    fixed.put("posMode", "one_way_mode");
                    fixed.remove("posSide");
                    fixed.remove("tradeSide");
                }
                recovery.add("포지션 모드에 맞춰 주문 형식 변경(" + (toHedge ? "양방향" : "단방향") + ")");
                return fixed;
            }

            /* 3) 증거금 부족 — 가용 잔고의 95% 안으로 수량을 줄인다 */
            if (BitgetErrors.isInsufficient(code, msg)) {
                JSONObject acct = accounts(keys);
                double available = acct.optDouble("available", 0);
                double price = num(params.optString("price", ""));
                if (!(price > 0)) price = lastPriceCached(symbol);
                double leverage = Math.max(1, params.optDouble("leverageHint", 1));
                if (!(available > 0) || !(price > 0)) return null;
                double maxQty = available * AVAILABLE_MARGIN_RATIO * leverage / price;
                ContractLimits lim = contractLimits(symbol);
                String size = floorToStep(
                        maxQty,
                        lim != null ? lim.volumePlace : 8,
                        lim != null ? lim.sizeMultiplier : 0);
                if (size.isEmpty() || !(num(size) > 0)) return null;
                JSONObject fixed = new JSONObject(params.toString());
                fixed.put("size", size);
                recovery.add("가용 증거금 $"
                        + String.format(Locale.US, "%,.2f", available)
                        + " 의 95% 로 수량 축소");
                return fixed;
            }

            /* 4) TP/SL 방향·가격 — 현재가 기준으로 안전 여유를 두고 다시 맞춘다 */
            if (BitgetErrors.isTpSl(code, msg)) {
                double price = lastPriceCached(symbol);
                if (!(price > 0)) return null;
                JSONObject fixed = new JSONObject(params.toString());
                boolean buy = "buy".equalsIgnoreCase(fixed.optString("side", "buy"));
                boolean closing = "close".equalsIgnoreCase(fixed.optString("tradeSide", ""))
                        || "true".equalsIgnoreCase(fixed.optString("reduceOnly", ""));
                if (closing) return null;
                ContractLimits lim = contractLimits(symbol);
                double tick = lim == null ? price * 0.0001 : lim.priceEndStep * Math.pow(10, -lim.pricePlace);
                double gap = Math.max(price * 0.002, tick * 2);
                String tp = fixed.optString("presetStopSurplusPrice", "");
                String sl = fixed.optString("presetStopLossPrice", "");
                boolean changed = false;
                if (!tp.isEmpty()) {
                    double tpValue = num(tp);
                    boolean bad = buy ? tpValue <= price + gap : tpValue >= price - gap;
                    if (bad) {
                        // 목표가가 이미 지나쳤다 — 목표가를 억지로 옮기지 않고 TP만 빼고 손절은 유지한다.
                        fixed.remove("presetStopSurplusPrice");
                        recovery.add("목표가가 현재가를 이미 지나 목표가 설정을 뺌(손절은 유지)");
                        changed = true;
                    }
                }
                if (!sl.isEmpty()) {
                    double slValue = num(sl);
                    boolean bad = buy ? slValue >= price - gap : slValue <= price + gap;
                    if (bad) {
                        // 손절가가 현재가 반대편이면 그대로 두면 즉시 손절 — 이 진입은 포기한다.
                        return null;
                    }
                }
                if (changed) return fixed;
                return null;
            }

            /* 5) 계정 종류(통합/클래식) — sendOrder 가 이미 전환을 시도한다. 캐시를 비우고 한 번 더 */
            if (BitgetErrors.isRetryable(code, msg) && BitgetErrors.kindOf(code, msg) == BitgetErrors.Kind.ACCOUNT_MODE) {
                forgetSettings(keys);
                recovery.add("계정 종류(통합/클래식) 전환 후 재시도");
                return new JSONObject(params.toString());
            }

            /* 6) 일시 오류·레이트리밋 — 짧게 쉬고 같은 주문을 다시 보낸다 */
            if (BitgetErrors.isRetryable(code, msg)) {
                Thread.sleep(700L);
                recovery.add("일시 오류 재시도");
                return new JSONObject(params.toString());
            }

            /* 7) 종목 폐지·거래 제한 — 재시도해도 같다. 서비스가 오늘 제외 목록에 넣는다 */
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 계약 단위 캐시 무효화 — 45115/40808 뒤에 최신 계약 정보를 다시 읽는다 */
    public static void forgetContract(String symbol) {
        if (symbol == null) return;
        LIMITS.remove(symbol);
        LIMITS_FAILED_AT.remove(symbol);
    }

    /** 계정 설정 캐시 무효화 — 포지션 모드·마진 모드를 다시 읽는다 */
    public static void forgetSettings(Keys keys) {
        if (keys == null) return;
        AccountCache c = CACHE.get(keys.cacheKey());
        if (c == null) return;
        c.settingsAt = 0L;
        c.holdMode = "";
        c.marginModes.clear();
    }

    /** 25212(중복 clientOid) — 이미 접수된 주문이므로 성공으로 본다(서비스가 재시도 루프에 빠지지 않게). */
    private static JSONObject duplicateResult(Keys keys, JSONObject params) throws Exception {
        JSONObject out = new JSONObject();
        out.put("orderId", "");
        out.put("clientOid", params == null ? "" : params.optString("clientOid", ""));
        out.put("duplicate", true);
        out.put("accountMode", knownMode(keys));
        return out;
    }

    /**
     * 포지션 시장가 청산 — 문서의 방향 규칙을 그대로 쓴다.
     *   헤지   : 롱 청산 = sell + posSide=long (v2 는 tradeSide=close) · 숏 청산 = buy + posSide=short
     *   단방향 : 롱 청산 = sell + reduceOnly · 숏 청산 = buy + reduceOnly
     * `posSide` 는 **청산할 포지션의 방향**이다. 주문 side 로 추론하면 롱 청산이 숏 진입으로 뒤집힌다.
     */
    public static JSONObject closePosition(
            Keys keys,
            String symbol,
            String holdSide,
            String size,
            String posMode,
            String marginMode,
            String clientOid) throws Exception {
        if (symbol == null || symbol.isEmpty()) throw new ApiException("symbol", "종목이 없습니다.");
        if (!(num(size) > 0)) throw new ApiException(GUARD_SIZE, "청산할 수량이 없습니다.");
        boolean hedge = "hedge_mode".equals(posMode);
        boolean longSide = !"short".equalsIgnoreCase(holdSide == null ? "" : holdSide);
        JSONObject p = new JSONObject();
        p.put("symbol", symbol);
        p.put("productType", PRODUCT);
        p.put("marginCoin", MARGIN_COIN);
        p.put("marginMode", marginMode == null || marginMode.isEmpty() ? symbolMarginMode(keys, symbol) : marginMode);
        p.put("size", size);
        p.put("side", longSide ? "sell" : "buy");
        p.put("orderType", "market");
        if (hedge) {
            p.put("tradeSide", "close");
            p.put("posSide", longSide ? "long" : "short");
        } else {
            p.put("reduceOnly", "true");
        }
        if (clientOid != null && !clientOid.isEmpty()) p.put("clientOid", clientOid);
        // 수량을 거래소 단위로 내림·검증(청산은 최소금액·TP 검사 제외)
        JSONObject prepared = prepareOrder(keys, p);
        try {
            return sendOrder(keys, prepared);
        } catch (ApiException e) {
            if (ERR_DUPLICATE_OID.equals(e.code)) return duplicateResult(keys, prepared);
            throw e;
        }
    }

    /** 반익절 결과 — closed/remaining 은 코인 수량 */
    public static final class PartialTpResult {
        public final boolean ok;
        public final String orderId;
        public final String clientOid;
        public final double closed;
        public final double remaining;
        public final double percent;
        public final String message;

        PartialTpResult(boolean ok, String orderId, String clientOid, double closed, double remaining, double percent, String message) {
            this.ok = ok;
            this.orderId = orderId == null ? "" : orderId;
            this.clientOid = clientOid == null ? "" : clientOid;
            this.closed = closed;
            this.remaining = remaining;
            this.percent = percent;
            this.message = message == null ? "" : message;
        }
    }

    /**
     * 📊 부분 익절(기본 50%) — 지금 포지션 수량을 읽어 `percent`% 만큼 시장가로 축소한다 (v1.7.0).
     *  · 계산 규칙은 `PositionOrders.partialSplit` — 거래소 수량 단위로 내림·최소 수량 검사 후 주문한다.
     *  · 청산 방향·reduceOnly 규칙은 `closePosition` 이 계좌 모드(헤지/단방향)에 맞춰 고른다.
     */
    public static PartialTpResult partialTp(
            Keys keys, String symbol, String holdSide, double percent, String posMode) throws Exception {
        JSONArray positions = positions(keys);
        double total = 0;
        for (int i = 0; i < positions.length(); i++) {
            JSONObject p = positions.optJSONObject(i);
            if (p == null) continue;
            if (!symbol.equalsIgnoreCase(p.optString("symbol", ""))) continue;
            if (!holdSide.equalsIgnoreCase(p.optString("holdSide", ""))) continue;
            total += p.optDouble("total", 0);
        }
        ContractLimits lim = contractLimits(symbol);
        int volumePlace = lim == null ? 8 : lim.volumePlace;
        double sizeMultiplier = lim == null ? 0 : lim.sizeMultiplier;
        double minTradeNum = lim == null ? 0 : lim.minTradeNum;
        PositionOrders.Split split = PositionOrders.partialSplit(total, percent, volumePlace, sizeMultiplier, minTradeNum);
        if (!split.ok) {
            throw new ApiException(GUARD_SIZE, split.reason.isEmpty() ? "반익절 수량을 계산하지 못했습니다." : split.reason);
        }
        JSONObject res = closePosition(keys, symbol, holdSide, split.size, posMode, null, null);
        return new PartialTpResult(
                true,
                res.optString("orderId", ""),
                res.optString("clientOid", ""),
                split.closed,
                split.remaining,
                split.percent,
                "");
    }

    /* ------------------------------------------------------------------ *
     * 🛡 반익절 뒤 본절 스탑로스 (v1.6.4)
     *
     * 50% 반익절이 체결되면 남은 절반의 손절을 **본절가(진입가)** 로 거래소에 실제로 옮긴다.
     *   1) `orders-plan-pending?planType=profit_loss` 로 이 포지션의 SL 계획 주문을 찾고
     *   2) `modify-tpsl-order` 로 트리거만 바꾼다(가장 깔끔한 길).
     *   3) 수정이 안 되면(수량형 loss_plan·구계좌) `place-tpsl-order`(pos_loss)로 본절 SL를 **먼저** 등록하고
     *      옛 SL는 그 뒤에 취소한다 — 취소가 먼저 성공하고 등록이 실패하면 무방비가 되기 때문.
     * 실패해도 반익절은 이미 끝난 상태이므로 예외를 던지지 않고 결과로 알린다(서비스가 로그만 남긴다).
     * ------------------------------------------------------------------ */

    /** 본절 SL 재설정 결과 */
    public static final class BreakevenResult {
        public final boolean ok;
        /** 'modify' 기존 SL 수정 · 'place' 새 SL 등록 · 'already' 이미 본절 이상 · 'none' 실패 */
        public final String via;
        public final String trigger;
        public final String orderId;
        public final String message;

        BreakevenResult(boolean ok, String via, String trigger, String orderId, String message) {
            this.ok = ok;
            this.via = via;
            this.trigger = trigger == null ? "" : trigger;
            this.orderId = orderId == null ? "" : orderId;
            this.message = message == null ? "" : message;
        }
    }

    /**
     * 손익절 계획 주문(TP/SL) 목록 — **계정 종류에 맞는 엔드포인트**로 읽는다(v1.7.1).
     *
     *  · 통합(UTA·v3) : `/api/v3/trade/unfilled-strategy-orders?category=USDT-FUTURES&type=tpsl`
     *    을 COTA 정규 형식(`planType`·`triggerPrice`·`orderId`·`posSide`·`size`)으로 바꿔 돌려준다.
     *  · 클래식(v2)   : `/api/v2/mix/order/orders-plan-pending?planType=profit_loss`
     *    (pos_profit·pos_loss·profit_plan·loss_plan·moving_plan 을 모두 포함)
     *  · 계정 종류 판별이 틀렸으면 `40084`/`40085` 를 보고 모드를 뒤집어 **한 번 더** 보낸다.
     *    v1.7.0 까지 이 조회가 v2 만 불렀기 때문에 통합계정에서 `40085` 로 실패해 늘 빈 목록이었고,
     *    그 결과 반익절 뒤 본절 SL 이동이 "기존 손절 없음"으로 판단됐다.
     */
    public static JSONArray pendingTpslOrders(Keys keys, String symbol) throws Exception {
        String mode = accountMode(keys);
        if (MODE_UTA.equals(mode)) {
            try {
                return pendingTpslOrdersUta(keys, symbol);
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_CLASSIC);
                return pendingTpslOrdersClassic(keys, symbol);
            }
        }
        try {
            return pendingTpslOrdersClassic(keys, symbol);
        } catch (ApiException e) {
            if (!ERR_UTA_MODE.equals(e.code)) throw e;
            switchMode(keys, MODE_UTA);
            return pendingTpslOrdersUta(keys, symbol);
        }
    }

    /** v2(클래식) 계획 주문 목록 */
    private static JSONArray pendingTpslOrdersClassic(Keys keys, String symbol) throws Exception {
        StringBuilder path = new StringBuilder("/api/v2/mix/order/orders-plan-pending")
                .append("?planType=profit_loss&productType=").append(PRODUCT)
                .append("&marginCoin=").append(MARGIN_COIN);
        if (symbol != null && !symbol.isEmpty()) path.append("&symbol=").append(symbol);
        Object data = request(keys, "GET", path.toString(), null);
        if (data instanceof JSONObject) {
            JSONArray list = ((JSONObject) data).optJSONArray("entrustedList");
            if (list != null) return list;
        }
        return new JSONArray();
    }

    /**
     * v3(통합) 전략 주문 → COTA 정규 계획 주문 목록.
     *  · 한 행에 `stopLoss`·`takeProfit` 이 같이 올 수 있어 `pos_loss`/`pos_profit` 두 행으로 쪼갠다
     *    (변환 규칙은 `UtaTpsl.plans` — javac 단위 검증).
     *  · 문서상 조회에 symbol 필터가 없어 전체를 받아 여기서 거른다(응답은 2초 캐시).
     */
    private static JSONArray pendingTpslOrdersUta(Keys keys, String symbol) throws Exception {
        JSONArray raw = utaStrategyOrders(keys);
        JSONArray out = new JSONArray();
        String want = symbol == null ? "" : symbol.trim();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject row = raw.optJSONObject(i);
            if (row == null) continue;
            if (!want.isEmpty() && !want.equalsIgnoreCase(row.optString("symbol", ""))) continue;
            String orderId = row.optString("orderId", row.optString("clientOid", ""));
            for (java.util.Map<String, String> plan : UtaTpsl.plans(
                    orderId,
                    row.optString("posSide", ""),
                    row.optString("qty", ""),
                    row.optString("stopLoss", ""),
                    row.optString("takeProfit", ""),
                    row.optString("marginMode", ""),
                    row.optString("tpslMode", ""))) {
                out.put(new JSONObject(plan));
            }
        }
        return out;
    }

    /** v3 미체결 전략 주문 원본(TP/SL) — 2초 캐시 */
    private static JSONArray utaStrategyOrders(Keys keys) throws Exception {
        String id = keys.cacheKey();
        long now = System.currentTimeMillis();
        Object[] cached = UTA_TPSL_CACHE.get(id);
        if (cached != null && now - (Long) cached[1] < UTA_TPSL_TTL_MS) return (JSONArray) cached[0];
        Object data = request(keys, "GET",
                "/api/v3/trade/unfilled-strategy-orders?category=" + PRODUCT + "&type=" + UtaTpsl.TYPE_TPSL,
                null);
        JSONArray list = new JSONArray();
        if (data instanceof JSONArray) {
            list = (JSONArray) data;
        } else if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            JSONArray inner = d.optJSONArray("list");
            if (inner == null) inner = d.optJSONArray("entrustedList");
            if (inner != null) list = inner;
        }
        UTA_TPSL_CACHE.put(id, new Object[]{list, now});
        return list;
    }

    /** 이 포지션의 손절 계획 주문 — 헤지/단방향 규칙은 `BreakevenRule.matchesPosition` 과 같다 */
    private static JSONObject findStopLossPlan(Keys keys, String symbol, String holdSide, boolean hedge) {
        try {
            JSONArray list = pendingTpslOrders(keys, symbol);
            for (int i = 0; i < list.length(); i++) {
                JSONObject p = list.optJSONObject(i);
                if (p == null) continue;
                if (!BreakevenRule.isStopLossPlan(p.optString("planType", ""))) continue;
                if (!BreakevenRule.matchesPosition(p.optString("posSide", ""), holdSide, hedge)) continue;
                return p;
            }
        } catch (Exception ignored) {
            // 조회 실패 — 아래에서 새 SL 등록을 시도한다(등록된 SL 이 있으면 더 가까운 쪽이 먼저 걸린다).
        }
        return null;
    }

    /**
     * 이 포지션의 손절을 본절가로 옮긴다.
     *
     * v1.7.1 — **계정 종류에 맞는 경로**로 보낸다(예전에는 v2 전용이라 통합계정에서 늘 실패했다).
     *   · 통합(UTA): `unfilled-strategy-orders` 로 기존 SL 을 찾아 `modify-strategy-order` →
     *     실패하면 `place-strategy-order` 로 본절 SL 을 **먼저** 등록하고 옛 주문을 `cancel-strategy-order` 로 취소.
     *   · 클래식(v2): `modify-tpsl-order` → `place-tpsl-order` (+ `cancel-plan-order`).
     *   · 모드 판별이 틀렸으면(40084/40085) 모드를 뒤집어 반대 경로로 한 번 더 시도한다.
     *
     * 실패해도 반익절은 이미 끝난 상태이므로 예외를 던지지 않고 결과로 알린다
     * (서비스가 "다음 주기 재시도"를 예약한다 — `BreakevenRule.shouldRetry`).
     *
     * @param holdSide `long` / `short`
     * @param entry    진입가(본절 기준) — 포지션 openPriceAvg 를 넣는다
     */
    public static BreakevenResult moveStopToBreakeven(
            Keys keys, String symbol, String holdSide, double entry, String posMode) {
        boolean hedge = "hedge_mode".equals(posMode);
        boolean longSide = !"short".equalsIgnoreCase(holdSide == null ? "" : holdSide);
        int[] tick = contractTick(symbol);
        int place = tick == null ? 8 : tick[0];
        int step = tick == null ? 1 : tick[1];
        String trigger = BreakevenRule.triggerPrice(longSide, entry, place, step);
        if (trigger.isEmpty()) {
            return new BreakevenResult(false, "none", "", "", "본절가를 계산하지 못했습니다.");
        }

        String mode;
        try {
            mode = accountMode(keys);
        } catch (Exception e) {
            // 계정 종류를 못 읽어도 본절 이동은 시도한다 — 실패하면 아래에서 모드를 뒤집어 한 번 더.
            mode = MODE_CLASSIC;
        }
        boolean uta = MODE_UTA.equals(mode);
        Attempt attempt = uta
                ? attemptUta(keys, symbol, holdSide, entry, hedge, longSide, trigger)
                : attemptClassic(keys, symbol, holdSide, entry, hedge, longSide, trigger);
        if (attempt.modeMismatch) {
            // 반대 계좌 종류로 한 번만 더 — 두 번 다 40084/40085 면 모드를 판별하지 못한 것이다.
            if (uta) {
                switchMode(keys, MODE_CLASSIC);
                attempt = attemptClassic(keys, symbol, holdSide, entry, hedge, longSide, trigger);
            } else {
                switchMode(keys, MODE_UTA);
                attempt = attemptUta(keys, symbol, holdSide, entry, hedge, longSide, trigger);
            }
            if (attempt.modeMismatch) {
                return new BreakevenResult(false, "none", trigger, "",
                        "계좌 종류(통합/클래식)를 판별하지 못해 손절을 옮기지 못했습니다.");
            }
        }
        return new BreakevenResult(attempt.ok, attempt.via, trigger, attempt.orderId, attempt.message);
    }

    /** 본절 이동 한 번의 결과 — 모드 불일치(40084/40085)를 따로 표시해 반대 경로로 재시도한다 */
    private static final class Attempt {
        boolean ok;
        boolean modeMismatch;
        String via = "none";
        String orderId = "";
        String message = "";

        static Attempt done(String via, String orderId) {
            Attempt a = new Attempt();
            a.ok = true;
            a.via = via;
            a.orderId = orderId == null ? "" : orderId;
            return a;
        }

        static Attempt mismatch() {
            Attempt a = new Attempt();
            a.modeMismatch = true;
            return a;
        }

        static Attempt failed(String message) {
            Attempt a = new Attempt();
            a.message = message == null ? "" : message;
            return a;
        }
    }

    /** 계정 종류에 따른 모드 불일치 코드인가 */
    private static boolean isModeMismatch(ApiException e, boolean uta) {
        return uta ? ERR_CLASSIC_MODE.equals(e.code) : ERR_UTA_MODE.equals(e.code);
    }

    /** 본절 이동 — v2(클래식) 경로 */
    private static Attempt attemptClassic(Keys keys, String symbol, String holdSide, double entry,
                                          boolean hedge, boolean longSide, String trigger) {
        JSONObject existing = findStopLossPlan(keys, symbol, holdSide, hedge);
        String existingId = existing == null ? "" : existing.optString("orderId", existing.optString("clientOid", ""));
        if (existing != null) {
            double current = num(existing.optString("triggerPrice", "0"));
            if (!BreakevenRule.worthMoving(longSide, current, entry)) {
                return Attempt.done("already", existingId);
            }
            // 1) 기존 손절 주문의 트리거만 바꾼다 — 포지션 TP/SL 이면 size 는 빈 문자열이다.
            if (!existingId.isEmpty()) {
                try {
                    JSONObject body = new JSONObject();
                    body.put("marginCoin", MARGIN_COIN);
                    body.put("productType", PRODUCT);
                    body.put("symbol", symbol);
                    body.put("orderId", existingId);
                    body.put("size", "");
                    body.put("triggerPrice", trigger);
                    body.put("triggerType", "mark_price");
                    body.put("executePrice", "0");
                    Object res = request(keys, "POST", "/api/v2/mix/order/modify-tpsl-order", body);
                    String oid = res instanceof JSONObject ? ((JSONObject) res).optString("orderId", existingId) : existingId;
                    return Attempt.done("modify", oid);
                } catch (ApiException e) {
                    if (isModeMismatch(e, false)) return Attempt.mismatch();
                    // 수정 미지원(수량형 loss_plan 등) — 아래에서 새 SL 등록 후 옛 SL 취소.
                } catch (Exception ignored) {
                    /* 위와 같다 */
                }
            }
        }

        // 2) 본절 포지션 손절(pos_loss)을 먼저 등록한다.
        try {
            JSONObject body = new JSONObject();
            body.put("marginCoin", MARGIN_COIN);
            body.put("productType", PRODUCT);
            body.put("symbol", symbol);
            body.put("planType", "pos_loss");
            body.put("triggerPrice", trigger);
            body.put("triggerType", "mark_price");
            body.put("executePrice", "0");
            // 문서 규칙: 헤지 = long/short, 단방향 = buy/sell
            body.put("holdSide", hedge ? (longSide ? "long" : "short") : (longSide ? "buy" : "sell"));
            Object res = request(keys, "POST", "/api/v2/mix/order/place-tpsl-order", body);
            String oid = res instanceof JSONObject ? ((JSONObject) res).optString("orderId", "") : "";
            // 새 SL 이 실제로 걸린 뒤에만 옛 SL 를 취소한다(무방비 구간을 만들지 않는다).
            if (existing != null) cancelPlanOrder(keys, symbol, existingId);
            return Attempt.done("place", oid);
        } catch (ApiException e) {
            if (isModeMismatch(e, false)) return Attempt.mismatch();
            return Attempt.failed(e.friendly());
        } catch (Exception e) {
            return Attempt.failed(String.valueOf(e.getMessage()));
        }
    }

    /** 본절 이동 — v3(통합) 경로 */
    private static Attempt attemptUta(Keys keys, String symbol, String holdSide, double entry,
                                      boolean hedge, boolean longSide, String trigger) {
        JSONObject existing = findStopLossPlan(keys, symbol, holdSide, hedge);
        String existingId = existing == null ? "" : existing.optString("orderId", existing.optString("clientOid", ""));
        if (existing != null) {
            double current = num(existing.optString("triggerPrice", "0"));
            if (!BreakevenRule.worthMoving(longSide, current, entry)) {
                return Attempt.done("already", existingId);
            }
            // 1) 전략 주문의 손절 트리거만 바꾼다.
            if (!existingId.isEmpty()) {
                try {
                    Object res = request(keys, "POST", "/api/v3/trade/modify-strategy-order",
                            new JSONObject(UtaTpsl.modifyBody(existingId, trigger)));
                    String oid = res instanceof JSONObject ? ((JSONObject) res).optString("orderId", existingId) : existingId;
                    return Attempt.done("modify", oid);
                } catch (ApiException e) {
                    if (isModeMismatch(e, true)) return Attempt.mismatch();
                    // 수정 미지원(부분 TP/SL·구주문 등) — 새 전략 주문을 등록하고 옛 주문을 취소한다.
                } catch (Exception ignored) {
                    /* 위와 같다 */
                }
            }
        }

        // 2) 본절 손절 전략 주문(tpsl·full)을 먼저 등록한다.
        String oidKey = UtaTpsl.clientOid(symbol, holdSide, trigger);
        try {
            Object res = request(keys, "POST", "/api/v3/trade/place-strategy-order",
                    new JSONObject(UtaTpsl.placeBody(
                            symbol, holdSide, hedge, symbolMarginMode(keys, symbol), trigger, oidKey)));
            String oid = res instanceof JSONObject ? ((JSONObject) res).optString("orderId", "") : "";
            if (existing != null) cancelPlanOrder(keys, symbol, existingId);
            return Attempt.done("place", oid);
        } catch (ApiException e) {
            if (isModeMismatch(e, true)) return Attempt.mismatch();
            if (ERR_DUPLICATE_OID.equals(e.code)) {
                // 같은 clientOid 로 이미 접수됨 — 앞선 시도(응답 유실)의 본절 SL 이 살아 있다.
                // 옛 손절은 본절선보다 멀어 먼저 걸리지 않으므로 그대로 둔다.
                return Attempt.done("place", "");
            }
            return Attempt.failed(e.friendly());
        } catch (Exception e) {
            return Attempt.failed(String.valueOf(e.getMessage()));
        }
    }

    /** 계획 주문 취소 — 실패해도 예외를 던지지 않는다(본절 SL 은 그대로 살아 있다). 계정 종류별 엔드포인트(v1.7.1) */
    private static void cancelPlanOrder(Keys keys, String symbol, String orderId) {
        if (orderId == null || orderId.isEmpty()) return;
        String mode;
        try {
            mode = accountMode(keys);
        } catch (Exception e) {
            mode = MODE_CLASSIC;
        }
        if (MODE_UTA.equals(mode)) {
            try {
                request(keys, "POST", "/api/v3/trade/cancel-strategy-order",
                        new JSONObject(UtaTpsl.cancelBody(orderId)));
                return;
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) return;
                switchMode(keys, MODE_CLASSIC);
            } catch (Exception ignored) {
                return;
            }
        }
        try {
            JSONObject body = new JSONObject();
            body.put("marginCoin", MARGIN_COIN);
            body.put("productType", PRODUCT);
            body.put("symbol", symbol);
            body.put("orderId", orderId);
            request(keys, "POST", "/api/v2/mix/order/cancel-plan-order", body);
        } catch (Exception ignored) {
            // 옛 SL 이 남아도 새 본절 SL 이 더 가까워 먼저 걸린다 — 위험은 제한적이다.
        }
    }

    /** 실제 전송 — 계정 모드별 엔드포인트 선택과 40084/40085 폴백 */
    private static JSONObject sendOrder(Keys keys, JSONObject params) throws Exception {
        String mode = accountMode(keys);
        Object data;
        if (MODE_UTA.equals(mode)) {
            try {
                data = request(keys, "POST", "/api/v3/trade/place-order", orderBodyV3(keys, params));
            } catch (ApiException e) {
                if (!ERR_CLASSIC_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_CLASSIC);
                data = request(keys, "POST", "/api/v2/mix/order/place-order", orderBodyV2(params));
            }
        } else {
            try {
                data = request(keys, "POST", "/api/v2/mix/order/place-order", orderBodyV2(params));
            } catch (ApiException e) {
                if (!ERR_UTA_MODE.equals(e.code)) throw e;
                switchMode(keys, MODE_UTA);
                data = request(keys, "POST", "/api/v3/trade/place-order", orderBodyV3(keys, params));
            }
        }
        JSONObject out = new JSONObject();
        if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            out.put("orderId", d.optString("orderId", ""));
            out.put("clientOid", d.optString("clientOid", params == null ? "" : params.optString("clientOid", "")));
        }
        out.put("accountMode", knownMode(keys));
        return out;
    }

    /* ------------------------------------------------------------------ *
     * 호가 단위(tick) — 45115 "The price you enter should be a multiple of 0.01"
     * ------------------------------------------------------------------ */

    /**
     * 가격 → 호가 배수로 반올림한 문자열.
     *   최소 호가 = priceEndStep × 10^(-pricePlace)  (BTC 0.1 · ETH/BNB/MSTR 0.01 · 스텝5 코인 0.0005)
     * 신호의 목표가·손절가는 진입가 ± ATR 로 계산되어 소수 꼬리가 남는다 — 주문 직전에 여기서 맞춘다.
     *   roundToTick(91234.567, 1, 1) → "91234.6"
     *   roundToTick(3456.789, 2, 1)  → "3456.79"
     *   roundToTick(0.00062, 4, 5)  → "0.0005"
     */
    public static String roundToTick(double price, int pricePlace, int priceEndStep) {
        if (!(price > 0)) return "";
        int pp = Math.max(0, Math.min(8, pricePlace));
        int step = priceEndStep > 0 ? priceEndStep : 1;
        BigDecimal scale = BigDecimal.TEN.pow(pp);
        BigDecimal stepDec = BigDecimal.valueOf(step);
        BigDecimal ticks = BigDecimal.valueOf(price).multiply(scale).divide(stepDec, 0, RoundingMode.HALF_UP);
        if (ticks.signum() <= 0) ticks = BigDecimal.ONE; // 0 호가 방지 — 최소 한 틱
        BigDecimal scaled = ticks.multiply(stepDec);
        return new BigDecimal(scaled.toBigIntegerExact(), pp).stripTrailingZeros().toPlainString();
    }

    /**
     * 계약의 주문 단위 — 공개 계약 API(`/api/v2/mix/market/contracts`) 값.
     *  · pricePlace·priceEndStep : 최소 호가 = priceEndStep × 10^(-pricePlace)
     *  · volumePlace·minTradeNum : 수량 소수 자리·최소 수량
     *  · minTradeUSDT            : 최소 주문 금액(보통 5 USDT)
     */
    public static final class ContractLimits {
        public final int pricePlace;
        public final int priceEndStep;
        public final int volumePlace;
        public final double minTradeNum;
        public final double minTradeUSDT;
        /**
         * 수량 배수(sizeMultiplier) — BTC 0.0001 · MSTR 0.01 처럼 10^-volumePlace 와 같은 값이거나,
         * 1·10 처럼 **더 큰** 단위다. 실제 최소 주문 단위 = max(10^-volumePlace, sizeMultiplier).
         */
        public final double sizeMultiplier;
        /** 거래소 종목 최대 레버리지(maxLever) — 모르면 0(공격적 유동 배율은 안전 상한 100x) */
        public final int maxLever;

        ContractLimits(
                int pricePlace,
                int priceEndStep,
                int volumePlace,
                double minTradeNum,
                double minTradeUSDT,
                double sizeMultiplier,
                int maxLever) {
            this.pricePlace = pricePlace;
            this.priceEndStep = priceEndStep;
            this.volumePlace = volumePlace;
            this.minTradeNum = minTradeNum;
            this.minTradeUSDT = minTradeUSDT;
            this.sizeMultiplier = sizeMultiplier > 0 ? sizeMultiplier : 0;
            this.maxLever = Math.max(0, maxLever);
        }
    }

    /** 종목 계약 단위 — 공개 계약 API에서 읽고 30분 캐시. 실패하면 null(실패도 60초 기억). */
    public static ContractLimits contractLimits(String symbol) {
        if (symbol == null || symbol.isEmpty()) return null;
        ContractLimits cached = LIMITS.get(symbol);
        if (cached != null) return cached;
        Long failedAt = LIMITS_FAILED_AT.get(symbol);
        long now = System.currentTimeMillis();
        if (failedAt != null && now - failedAt < LIMITS_FAIL_TTL_MS) return null;
        try {
            Object data = publicGet("/api/v2/mix/market/contracts?symbol=" + encode(symbol) + "&productType=" + PRODUCT);
            JSONObject row = null;
            if (data instanceof JSONArray) {
                JSONArray arr = (JSONArray) data;
                if (arr.length() > 0) row = arr.optJSONObject(0);
            } else if (data instanceof JSONObject) {
                row = (JSONObject) data;
            }
            if (row == null) {
                LIMITS_FAILED_AT.put(symbol, now);
                return null;
            }
            double place = num(row.optString("pricePlace", ""));
            double step = num(row.optString("priceEndStep", ""));
            if (place < 0 || place > 8) {
                LIMITS_FAILED_AT.put(symbol, now);
                return null;
            }
            int pp = (int) Math.round(place);
            int endStep = (int) Math.round(step);
            if (endStep <= 0) endStep = 1;
            double volume = num(row.optString("volumePlace", ""));
            int vp = volume < 0 || volume > 8 ? 0 : (int) Math.round(volume);
            double maxLever = num(row.optString("maxLever", ""));
            ContractLimits out = new ContractLimits(
                    pp,
                    endStep,
                    vp,
                    num(row.optString("minTradeNum", "")),
                    num(row.optString("minTradeUSDT", "")),
                    num(row.optString("sizeMultiplier", "")),
                    maxLever > 0 && maxLever < 10000 ? (int) Math.round(maxLever) : 0);
            LIMITS.put(symbol, out);
            LIMITS_FAILED_AT.remove(symbol);
            return out;
        } catch (Exception e) {
            LIMITS_FAILED_AT.put(symbol, now);
            return null;
        }
    }

    /** 호환용 — {pricePlace, priceEndStep} */
    public static int[] contractTick(String symbol) {
        ContractLimits lim = contractLimits(symbol);
        if (lim == null) return null;
        return new int[]{lim.pricePlace, lim.priceEndStep};
    }

    /**
     * 수량 → 거래소 수량 단위로 **내림**(계획한 리스크를 넘기지 않게)한 문자열.
     *   floorToStep(40762.5, 0) → "40762" · floorToStep(1.234, 2) → "1.23"
     * maxDecimalPlaces(8) 를 넘는 소수는 과학적 표기법 대신 고정 소수로 쓴다.
     */
    /**
     * 수량 → max(10^-volumePlace, sizeMultiplier) 단위로 내림.
     *   BTC(volumePlace=4 · 0.0001) → 0.0001 · MSTR(2 · 0.01) → 0.01 · (2 · 1) → 1 · (0 · 10) → 10
     */
    public static String floorToStep(double qty, int volumePlace, double sizeMultiplier) {
        return QtyStep.floor(qty, volumePlace, sizeMultiplier);
    }

    /** 마지막 체결가(5초 캐시) — 주문 직전 TP/SL 방향 검사에 쓴다. 실패하면 0 */
    public static double lastPriceCached(String symbol) {
        if (symbol == null || symbol.isEmpty()) return 0;
        double[] cached = QUOTE.get(symbol);
        long now = System.currentTimeMillis();
        if (cached != null && now - (long) cached[1] < QUOTE_TTL_MS) return cached[0];
        try {
            double price = lastPrice(symbol);
            if (price > 0) QUOTE.put(symbol, new double[]{price, now});
            return price;
        } catch (Exception e) {
            return cached == null ? 0 : cached[0];
        }
    }

    /**
     * 마감된 캔들(오래된 → 최신) — 조기 손절 판단용(v1.5.4). 각 행 {open, high, low, close}.
     *
     *  · 60초 캐시로 30~60초 감시 주기에서 거래소 호출을 늘리지 않는다.
     *  · API 응답 순서에 의존하지 않고 시각으로 정렬하며, **아직 마감되지 않은 봉은 버린다**
     *    (진행 중 봉의 꼬리로 조기 손절하지 않게).
     */
    public static double[][] candlesClosed(String symbol, String granularity, int limit, long barMs) {
        if (symbol == null || symbol.isEmpty()) return new double[0][];
        String key = symbol + "|" + granularity + "|" + limit;
        long now = System.currentTimeMillis();
        Object[] cached = CANDLE_CACHE.get(key);
        if (cached != null && now - (Long) cached[1] < CANDLE_TTL_MS) return (double[][]) cached[0];
        try {
            String path = "/api/v2/mix/market/candles?symbol=" + symbol
                    + "&productType=" + PRODUCT
                    + "&granularity=" + granularity
                    + "&limit=" + limit;
            Object data = publicGet(path);
            if (!(data instanceof JSONArray)) {
                return cached == null ? new double[0][] : (double[][]) cached[0];
            }
            JSONArray arr = (JSONArray) data;
            java.util.TreeMap<Long, double[]> rows = new java.util.TreeMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONArray row = arr.optJSONArray(i);
                if (row == null || row.length() < 5) continue;
                long ts = row.optLong(0, 0);
                double o = row.optDouble(1, 0);
                double h = row.optDouble(2, 0);
                double l = row.optDouble(3, 0);
                double c = row.optDouble(4, 0);
                if (ts <= 0 || !(c > 0)) continue;
                if (ts + barMs > now) continue; // 진행 중 봉 제외
                rows.put(ts, new double[]{o, h, l, c});
            }
            double[][] out = rows.values().toArray(new double[0][]);
            CANDLE_CACHE.put(key, new Object[]{out, now});
            return out;
        } catch (Exception e) {
            return cached == null ? new double[0][] : (double[][]) cached[0];
        }
    }

    /** 45115 대응 — 계약 호가로 TP/SL·지정가를 다시 맞춘 파라미터(바뀐 게 없으면 null) */
    static JSONObject withTickPrices(JSONObject params) {
        ContractLimits lim = contractLimits(params.optString("symbol", ""));
        if (lim == null) return null;
        try {
            JSONObject out = new JSONObject(params.toString());
            boolean changed = false;
            String[] keys = {"presetStopSurplusPrice", "presetStopLossPrice", "price"};
            for (String key : keys) {
                String raw = out.optString(key, "");
                if (raw.isEmpty()) continue;
                double value = num(raw);
                if (!(value > 0)) continue;
                String exact = roundToTick(value, lim.pricePlace, lim.priceEndStep);
                if (!exact.isEmpty() && !exact.equals(raw)) {
                    out.put(key, exact);
                    changed = true;
                }
            }
            // 수량도 거래소 단위로 다시 내린다 — 웹이 계약 정보 없이 보냈을 때 43006/40762 를 막는다.
            String size = out.optString("size", "");
            double qty = num(size);
            if (qty > 0) {
                String floored = floorToStep(qty, lim.volumePlace, lim.sizeMultiplier);
                if (!floored.isEmpty() && !floored.equals(size)) {
                    out.put("size", floored);
                    changed = true;
                }
            }
            return changed ? out : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 주문 전 정규화·검사 — 거래소가 거절할 주문을 **보내기 전에** 고치거나 막는다.
     *   · TP/SL·지정가 → 호가 배수 (45115/25244)
     *   · 수량 → volumePlace 내림 + 최소 수량/최소 금액 (45110/45111/43006/40762)
     *   · TP/SL 방향 → 현재가 기준 (25585~25592) — 이미 목표가를 지나쳤으면 25585 로 거절된다
     * 실패 시 `guard:size` / `guard:tp` 코드의 ApiException — 서비스는 '주문 실패'가 아니라 '진입 취소'로 기록한다.
     */
    static JSONObject prepareOrder(Keys keys, JSONObject params) throws ApiException {
        JSONObject out;
        try {
            out = new JSONObject(params.toString());
        } catch (Exception e) {
            throw new ApiException("params", "주문 파라미터를 읽을 수 없습니다.");
        }
        String symbol = out.optString("symbol", "");
        boolean closing = "close".equalsIgnoreCase(out.optString("tradeSide", ""))
                || "true".equalsIgnoreCase(out.optString("reduceOnly", ""))
                || "yes".equalsIgnoreCase(out.optString("reduceOnly", ""));
        try {
            ContractLimits lim = contractLimits(symbol);
            if (lim != null) {
                for (String key : new String[]{"presetStopSurplusPrice", "presetStopLossPrice", "price"}) {
                    String raw = out.optString(key, "");
                    if (raw.isEmpty()) continue;
                    double value = num(raw);
                    if (!(value > 0)) continue;
                    String exact = roundToTick(value, lim.pricePlace, lim.priceEndStep);
                    if (!exact.isEmpty()) out.put(key, exact);
                }
                String size = out.optString("size", "");
                double qty = num(size);
                if (qty > 0) {
                    String floored = floorToStep(qty, lim.volumePlace, lim.sizeMultiplier);
                    double flooredQty = num(floored);
                    if (flooredQty <= 0) {
                        throw new ApiException(GUARD_SIZE, String.format(Locale.US,
                                "주문 수량이 거래소 최소 단위(%.10f)보다 작아 주문하지 않았습니다. 리스크 %%나 시드를 키워 주세요.",
                                Math.pow(10, -lim.volumePlace)));
                    }
                    if (flooredQty < qty - 1e-12) out.put("size", floored);
                    if (!closing && lim.minTradeNum > 0 && flooredQty < lim.minTradeNum - 1e-12) {
                        throw new ApiException(GUARD_SIZE, String.format(Locale.US,
                                "주문 수량 %.8f 이 최소 수량 %.8f 보다 작아 주문하지 않았습니다.", flooredQty, lim.minTradeNum));
                    }
                }
                if (!closing && lim.minTradeUSDT > 0) {
                    double px = num(out.optString("price", ""));
                    if (!(px > 0)) px = lastPriceCached(symbol);
                    double notional = qty > 0 && px > 0 ? qty * px : 0;
                    if (notional > 0 && notional < lim.minTradeUSDT - 1e-9) {
                        throw new ApiException(GUARD_SIZE, String.format(Locale.US,
                                "주문 금액 $%,.2f 이 최소 주문 금액 $%,.2f 보다 작아 주문하지 않았습니다.",
                                notional, lim.minTradeUSDT));
                    }
                }
            }
            if (!closing) checkTpSlDirection(out, symbol, lim);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            /* 계약 정보를 못 읽어도 주문 자체는 보낸다(거래소가 최종 판단). */
        }
        return out;
    }

    /**
     * TP/SL 방향 검사 — 거래소 오류 25585~25592(최근가·지정가 기준)를 미리 막는다.
     *   롱: 손절가 < 현재가 < 목표가 · 숏: 목표가 < 현재가 < 손절가 (0.1% 여유)
     */
    private static void checkTpSlDirection(JSONObject out, String symbol, ContractLimits lim) throws ApiException {
        String tpRaw = out.optString("presetStopSurplusPrice", "");
        String slRaw = out.optString("presetStopLossPrice", "");
        if (tpRaw.isEmpty() && slRaw.isEmpty()) return;
        double price = lastPriceCached(symbol);
        if (!(price > 0)) return;
        boolean longSide = "buy".equalsIgnoreCase(out.optString("side", "buy"))
                && !"short".equalsIgnoreCase(out.optString("posSide", "long"));
        double tp = num(tpRaw);
        double sl = num(slRaw);
        double tick = lim == null ? 0 : lim.priceEndStep * Math.pow(10, -lim.pricePlace);
        double gap = Math.max(price * 0.0001, tick);
        if (longSide) {
            if (tp > 0 && tp <= price + gap) {
                throw new ApiException(GUARD_TP, String.format(Locale.US,
                        "현재가 %.8f 가 이미 목표가 %.8f 에 닿아 목표가를 걸 수 없습니다 — 진입을 건너뜁니다.", price, tp));
            }
            if (sl > 0 && sl >= price - gap) {
                throw new ApiException(GUARD_TP, String.format(Locale.US,
                        "현재가 %.8f 가 이미 손절가 %.8f 에 닿아 진입을 건너뜁니다.", price, sl));
            }
        } else {
            if (tp > 0 && tp >= price - gap) {
                throw new ApiException(GUARD_TP, String.format(Locale.US,
                        "현재가 %.8f 가 이미 목표가 %.8f 에 닿아 목표가를 걸 수 없습니다 — 진입을 건너뜁니다.", price, tp));
            }
            if (sl > 0 && sl <= price + gap) {
                throw new ApiException(GUARD_TP, String.format(Locale.US,
                        "현재가 %.8f 가 이미 손절가 %.8f 에 닿아 진입을 건너뜁니다.", price, sl));
            }
        }
    }

    /** v2 주문 body — 예전 그대로(size·productType·presetStopSurplusPrice) */
    static JSONObject orderBodyV2(JSONObject params) {
        JSONObject body = new JSONObject();
        try {
            body.put("symbol", params.optString("symbol"));
            body.put("productType", params.optString("productType", PRODUCT));
            body.put("marginMode", normalizeMarginMode(params.optString("marginMode", "isolated")));
            body.put("marginCoin", params.optString("marginCoin", MARGIN_COIN));
            body.put("size", params.optString("size"));
            body.put("side", params.optString("side"));
            body.put("orderType", params.optString("orderType", "market"));
            if ("limit".equals(params.optString("orderType")) && !params.optString("price", "").isEmpty()) {
                body.put("price", params.optString("price"));
                body.put("force", "gtc");
            }
            if (!params.optString("clientOid", "").isEmpty()) body.put("clientOid", params.optString("clientOid"));
            String tradeSide = params.optString("tradeSide", "");
            if (!tradeSide.isEmpty()) body.put("tradeSide", tradeSide);
            String reduceOnly = params.optString("reduceOnly", "");
            if ("true".equalsIgnoreCase(reduceOnly) || "yes".equalsIgnoreCase(reduceOnly)) body.put("reduceOnly", "true");
            String tp = params.optString("presetStopSurplusPrice", "");
            String sl = params.optString("presetStopLossPrice", "");
            if (!tp.isEmpty()) body.put("presetStopSurplusPrice", tp);
            if (!sl.isEmpty()) body.put("presetStopLossPrice", sl);
        } catch (Exception ignored) {}
        return body;
    }

    /** v3 주문 body — category·qty·posSide·takeProfit/stopLoss */
    private static JSONObject orderBodyV3(Keys keys, JSONObject params) throws Exception {
        // 자동 보정이 넘긴 모드(posMode)가 있으면 그 모드를 쓴다 — 거래소 계좌 설정과 다를 때 재시도용.
        String hint = params.optString("posMode", "");
        if ("hedge_mode".equals(hint) || "one_way_mode".equals(hint)) {
            return orderBodyV3(keys, params, "hedge_mode".equals(hint));
        }
        boolean hedge = "hedge_mode".equals(holdMode(keys, params.optString("symbol", "")));
        return orderBodyV3(keys, params, hedge);
    }

    static JSONObject orderBodyV3(Keys keys, JSONObject params, boolean hedge) {
        JSONObject body = new JSONObject();
        try {
            String side = params.optString("side", "buy");
            body.put("category", PRODUCT);
            body.put("symbol", params.optString("symbol"));
            body.put("qty", params.optString("size"));
            body.put("side", side);
            body.put("orderType", params.optString("orderType", "market"));
            if ("limit".equals(params.optString("orderType")) && !params.optString("price", "").isEmpty()) {
                body.put("price", params.optString("price"));
                body.put("timeInForce", "gtc");
            }
            // 계좌에 설정된 마진 모드를 그대로 따른다(교차→격리 전환은 포지션이 있으면 거절된다).
            body.put("marginMode", symbolMarginMode(keys, params.optString("symbol", "")));
            String posSide = params.optString("posSide", "");
            if (hedge) {
                if (posSide.isEmpty()) {
                    boolean close = "close".equalsIgnoreCase(params.optString("tradeSide", ""));
                    if (close) posSide = "buy".equalsIgnoreCase(side) ? "short" : "long";
                    else posSide = "buy".equalsIgnoreCase(side) ? "long" : "short";
                }
                body.put("posSide", posSide);
            }
            body.put("clientOid", clientOidV3(params.optString("clientOid", "")));
            if (!hedge) {
                String reduceOnly = params.optString("reduceOnly", "");
                if ("true".equalsIgnoreCase(reduceOnly) || "yes".equalsIgnoreCase(reduceOnly)) body.put("reduceOnly", "yes");
            }
            String tp = params.optString("presetStopSurplusPrice", "");
            String sl = params.optString("presetStopLossPrice", "");
            if (!tp.isEmpty()) {
                body.put("takeProfit", tp);
                body.put("tpOrderType", "market");
            }
            if (!sl.isEmpty()) {
                body.put("stopLoss", sl);
                body.put("slOrderType", "market");
            }
        } catch (Exception ignored) {}
        return body;
    }

    /** v3 clientOid 규칙 `^[.A-Z:/a-z0-9_-]{1,32}$` — v2 의 36자보다 짧다 */
    public static String clientOidV3(String raw) {
        String cleaned = raw == null ? "" : raw.replaceAll("[^.A-Za-z0-9:_/-]", "");
        if (cleaned.isEmpty()) return "cota";
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }

    /** 현재가 (Public) */
    public static double lastPrice(String symbol) throws Exception {
        Object data = publicGet("/api/v2/mix/market/ticker?symbol=" + encode(symbol) + "&productType=" + PRODUCT);
        if (data instanceof JSONArray && ((JSONArray) data).length() > 0) {
            JSONObject t = ((JSONArray) data).optJSONObject(0);
            if (t != null) return num(t.optString("lastPr", "0"));
        }
        return 0;
    }

    /* ------------------------------------------------------------------ *
     * JSON 숫자 도우미 — 비트겟은 숫자를 문자열로 준다.
     * ------------------------------------------------------------------ */

    public static double num(String value) {
        if (value == null || value.isEmpty() || "null".equals(value)) return 0;
        try {
            return Double.parseDouble(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static double number(JSONObject obj, String key, String fallbackKey) {
        String v = obj.optString(key, "");
        if (v == null || v.isEmpty()) v = obj.optString(fallbackKey, "0");
        return num(v);
    }

    /** 키 마스킹 — 화면에는 이 형태만 */
    public static String maskKey(String key) {
        if (key == null || key.isEmpty()) return "";
        if (key.length() <= 8) return key.substring(0, Math.min(2, key.length())) + "••••";
        return key.substring(0, 6) + "••••••" + key.substring(key.length() - 4);
    }

    /** 저장된 키로 Keys 묶음 */
    public static Keys keys(Context context) {
        return AutoTradeStore.keys(context);
    }
}
