package com.hw3238.bitgetscanner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 🟡 바이낸스 USDⓈ-M 선물(USDT-M Futures) REST 클라이언트 (v1.6.0).
 *
 * 비트겟과 같은 역할 — 서명·주문은 안드로이드에서만 일어나고 웹에는 마스킹된 상태만 돌려준다.
 *
 * ## 비트겟과 다른 점
 *  · **Passphrase 가 없다.** API Key + Secret 두 개만 쓴다.
 *  · 서명 = `HMAC-SHA256( secret, queryString )` 의 **hex 소문자**, 헤더 `X-MBX-APIKEY`,
 *    query 에 `timestamp`(ms) + `recvWindow=10000` 를 붙인다.
 *  · 실계좌 `https://fapi.binance.com` · 모의투자(테스트넷) `https://testnet.binancefuture.com`.
 *  · TP/SL 은 주문에 붙일 수 없다 → 진입(MARKET) 후 `TAKE_PROFIT_MARKET`·`STOP_MARKET`
 *    (closePosition=true) 을 따로 건다.
 *  · 포지션 모드: `/fapi/v1/positionSide/dual` → `dualSidePosition` true = 헤지(LONG/SHORT),
 *    false = 단방향(BOTH). 헤지 모드에서는 reduceOnly 를 보내지 않는다(거래소가 거절).
 *
 * 두 거래소의 오류 문구·분류는 `BinanceErrors` 가 같은 규칙으로 만든다.
 */
public final class BinanceApi {

    public static final String BASE = "https://fapi.binance.com";
    public static final String TESTNET = "https://testnet.binancefuture.com";

    /** 계약 단위·최소 금액 캐시 TTL */
    private static final long INFO_TTL_MS = 30 * 60_000L;
    private static final long INFO_FAIL_TTL_MS = 60_000L;
    private static final long QUOTE_TTL_MS = 5_000L;
    private static final long CANDLE_TTL_MS = 60_000L;
    /** 주문 전 수량·금액 안전 상한 — 계획한 리스크를 넘기지 않게 가용의 95% 까지 */
    public static final double AVAILABLE_MARGIN_RATIO = 0.95;

    private BinanceApi() {}

    /* ------------------------------------------------------------------ *
     * 키
     * ------------------------------------------------------------------ */

    public static final class Keys {
        public final String apiKey;
        public final String secret;
        public final boolean demo;

        public Keys(String apiKey, String secret, boolean demo) {
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.secret = secret == null ? "" : secret.trim();
            this.demo = demo;
        }

        public boolean complete() {
            return !apiKey.isEmpty() && !secret.isEmpty();
        }

        public String base() {
            return demo ? TESTNET : BASE;
        }
    }

    public static final class ApiException extends Exception {
        public final String code;
        public final java.util.List<String> recovery = new java.util.ArrayList<>();

        public ApiException(String code, String message) {
            super(message == null ? "" : message);
            this.code = code == null ? "" : code;
        }

        public String friendly() {
            return BinanceErrors.format(code, getMessage());
        }

        /** 종목 자체를 쓸 수 없음 → 오늘 제외 목록 */
        public boolean symbolGone() {
            return BinanceErrors.isSymbolGone(code, getMessage());
        }

        public ApiException recovered(String action) {
            recovery.add(action);
            return this;
        }
    }

    private static final ConcurrentHashMap<String, Object[]> INFO = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> INFO_FAILED_AT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BitgetApi.ContractLimits> LIMITS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, double[]> QUOTE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object[]> CANDLE = new ConcurrentHashMap<>();

    /* ------------------------------------------------------------------ *
     * 서명 · HTTP
     * ------------------------------------------------------------------ */

    /** query string → HMAC-SHA256 hex 소문자 */
    public static String sign(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    /** 서명 대상 문자열 — 보낸 query 와 **완전히 같은** 문자열이어야 한다. */
    public static String signedQuery(String params, long timestamp) {
        String base = params == null || params.isEmpty() ? "" : params + "&";
        return base + "timestamp=" + timestamp + "&recvWindow=10000";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    static boolean isRateLimited(String code) {
        return "429".equals(code) || "-1003".equals(code) || "418".equals(code);
    }

    /** Private 요청 — params 는 `a=1&b=2` 형태(JSONObject 로 받아 만든다). */
    public static JSONObject request(Keys keys, String method, String path, JSONObject params) throws Exception {
        try {
            return requestOnce(keys, method, path, params);
        } catch (ApiException e) {
            if (!isRateLimited(e.code) || !"GET".equalsIgnoreCase(method)) throw e;
            Thread.sleep(700L);
            return requestOnce(keys, method, path, params);
        }
    }

    private static JSONObject requestOnce(Keys keys, String method, String path, JSONObject params) throws Exception {
        String text = requestText(keys, method, path, params);
        return parse(0, text);
    }

    /** 서명 요청 → 응답 원문(JSONObject/JSONArray 모두 올 수 있는 엔드포인트용) */
    private static String requestText(Keys keys, String method, String path, JSONObject params) throws Exception {
        if (keys == null || !keys.complete()) throw new ApiException("no-keys", "API 키가 연결되지 않았습니다.");
        String query = queryOf(params);
        String signed = signedQuery(query, System.currentTimeMillis());
        String signature = sign(keys.secret, signed);
        String url = keys.base() + path + "?" + signed + "&signature=" + signature;

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("X-MBX-APIKEY", keys.apiKey);
        conn.setRequestProperty("User-Agent", "COTA-Android");
        if ("POST".equalsIgnoreCase(method)) {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
        }
        int status = conn.getResponseCode();
        String text = readBody(conn, status);
        // 최상위가 배열인 응답(positionRisk)은 여기서 오류만 보고 그대로 돌려준다
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.startsWith("[")) {
            if (status >= 400) throw new ApiException("http-" + status, "바이낸스 응답을 읽을 수 없습니다 (HTTP " + status + ")");
            return text;
        }
        parse(status, text);
        return text;
    }

    /** 배열 응답 — /fapi/v2/positionRisk */
    private static JSONArray requestArray(Keys keys, String method, String path, JSONObject params) throws Exception {
        String text = requestText(keys, method, path, params);
        try {
            return new JSONArray(text);
        } catch (Exception e) {
            throw new ApiException("http", "바이낸스 응답을 읽을 수 없습니다");
        }
    }

    private static String queryOf(JSONObject params) {
        if (params == null) return "";
        StringBuilder sb = new StringBuilder();
        java.util.Iterator<String> it = params.keys();
        while (it.hasNext()) {
            String key = it.next();
            String value = params.optString(key, "");
            if (value == null || value.isEmpty()) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(encode(key)).append('=').append(encode(value));
        }
        return sb.toString();
    }

    /** Public 요청 — 서명 없이 (exchangeInfo·가격·캔들) */
    public static JSONObject publicGet(Keys keys, String path) throws Exception {
        String base = keys == null ? BASE : keys.base();
        for (int attempt = 0; ; attempt++) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "COTA-Android");
                int status = conn.getResponseCode();
                String text = readBody(conn, status);
                try {
                    JSONObject obj = new JSONObject(text);
                    if (obj.has("code") && obj.optInt("code", 0) < 0) {
                        throw new ApiException(String.valueOf(obj.optInt("code", 0)), obj.optString("msg", ""));
                    }
                    return obj;
                } catch (ApiException ae) {
                    throw ae;
                } catch (Exception e) {
                    throw new ApiException("http-" + status, "바이낸스 응답을 읽을 수 없습니다 (HTTP " + status + ")");
                }
            } catch (ApiException e) {
                if (!isRateLimited(e.code) || attempt >= 2) throw e;
                Thread.sleep(400L * (attempt + 1));
            }
        }
    }

    private static String readBody(HttpURLConnection conn, int status) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream(),
                StandardCharsets.UTF_8))) {
            if (reader != null) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
            }
        } finally {
            conn.disconnect();
        }
        return sb.toString();
    }

    private static JSONObject parse(int status, String text) throws ApiException {
        JSONObject obj;
        try {
            obj = new JSONObject(text == null || text.isEmpty() ? "{}" : text);
        } catch (Exception e) {
            throw new ApiException("http-" + status, "바이낸스 응답을 읽을 수 없습니다 (HTTP " + status + ")");
        }
        int code = obj.optInt("code", 0);
        if (status >= 400 || code < 0) {
            throw new ApiException(String.valueOf(code), obj.optString("msg", "HTTP " + status));
        }
        return obj;
    }

    /* ------------------------------------------------------------------ *
     * 계좌 · 포지션
     * ------------------------------------------------------------------ */

    /** USDT-M 계좌 — equity(증거금 잔고) · 가용 · 미실현 손익. */
    public static JSONObject account(Keys keys) throws Exception {
        JSONObject res = request(keys, "GET", "/fapi/v2/account", null);
        double wallet = num(res.optString("totalWalletBalance", "0"));
        double unrealized = num(res.optString("totalUnrealizedProfit", "0"));
        double margin = num(res.optString("totalMarginBalance", "0"));
        double available = num(res.optString("availableBalance", "0"));
        double equity = margin > 0 ? margin : wallet + unrealized;
        JSONObject out = new JSONObject();
        out.put("equity", equity);
        out.put("available", available > 0 ? available : equity);
        out.put("unrealizedPL", unrealized);
        out.put("accountMode", "futures");
        out.put("posMode", posMode(keys));
        return out;
    }

    /** 단방향(BOTH) / 헤지(LONG·SHORT) 모드 — 실패하면 단방향으로 본다. */
    public static String posMode(Keys keys) {
        try {
            JSONObject res = request(keys, "GET", "/fapi/v1/positionSide/dual", null);
            return res.optBoolean("dualSidePosition", false) ? "hedge_mode" : "one_way_mode";
        } catch (Exception e) {
            return "one_way_mode";
        }
    }

    /**
     * 보유 포지션 — positionAmt != 0 만. 비트겟과 같은 모양으로 돌려준다
     * (symbol·holdSide·total·openPriceAvg·markPrice·unrealizedPL·leverage·marginSize·liquidationPrice·ctime).
     */
    public static JSONArray positions(Keys keys) throws Exception {
        JSONArray rows = requestArray(keys, "GET", "/fapi/v2/positionRisk", null);
        JSONArray out = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            double amt = num(row.optString("positionAmt", "0"));
            if (Math.abs(amt) < 1e-12) continue;
            String side = row.optString("positionSide", "BOTH").toUpperCase(Locale.ROOT);
            String holdSide = "LONG".equals(side) ? "long" : "SHORT".equals(side) ? "short" : (amt > 0 ? "long" : "short");
            JSONObject p = new JSONObject();
            p.put("symbol", row.optString("symbol", ""));
            p.put("holdSide", holdSide);
            p.put("total", Math.abs(amt));
            p.put("openPriceAvg", num(row.optString("entryPrice", "0")));
            p.put("markPrice", num(row.optString("markPrice", "0")));
            p.put("unrealizedPL", num(row.optString("unRealizedProfit", "0")));
            p.put("leverage", (int) Math.round(num(row.optString("leverage", "0"))));
            double margin = num(row.optString("isolatedMargin", "0"));
            if (!(margin > 0)) margin = num(row.optString("positionInitialMargin", "0"));
            p.put("marginSize", margin);
            p.put("liquidationPrice", num(row.optString("liquidationPrice", "0")));
            // 바이낸스 positionRisk 는 포지션에 걸린 TP/SL 을 돌려주지 않는다 → 0 (앱이 저장한 목표를 쓴다)
            p.put("presetStopSurplusPrice", 0);
            p.put("presetStopLossPrice", 0);
            p.put("ctime", row.optLong("updateTime", 0));
            out.put(p);
        }
        return out;
    }

    public static void setLeverage(Keys keys, String symbol, String leverage) throws Exception {
        JSONObject params = new JSONObject();
        params.put("symbol", symbol);
        params.put("leverage", leverage);
        request(keys, "POST", "/fapi/v1/leverage", params);
    }

    /** 격리(ISOLATED) 증거금 — 이미 격리면 -4046 이 오는데 정상이므로 무시한다. */
    public static void setMarginType(Keys keys, String symbol) {
        try {
            JSONObject params = new JSONObject();
            params.put("symbol", symbol);
            params.put("marginType", "ISOLATED");
            request(keys, "POST", "/fapi/v1/marginType", params);
        } catch (ApiException e) {
            if ("-4046".equals(e.code) || "-4047".equals(e.code)) return;
        } catch (Exception ignored) {
            /* 증거금 모드는 계좌 설정을 따르게 둔다 — 주문은 그대로 시도한다 */
        }
    }

    /* ------------------------------------------------------------------ *
     * 주문
     * ------------------------------------------------------------------ */

    /**
     * 주문 — 웹/서비스가 만든 body(비트겟 형식)를 바이낸스로 옮긴다.
     *  · size/quantity · side(buy/sell) · orderType(market/limit)
     *  · presetStopSurplusPrice → TAKE_PROFIT_MARKET, presetStopLossPrice → STOP_MARKET (closePosition)
     *  · posMode=hedge_mode 이면 positionSide(LONG/SHORT) 를 함께 보낸다.
     */
    public static JSONObject placeOrder(Keys keys, JSONObject body) throws Exception {
        if (body == null) throw new ApiException("guard:body", "주문 파라미터가 비어 있습니다.");
        String symbol = body.optString("symbol", "");
        if (symbol.isEmpty()) throw new ApiException("guard:symbol", "종목이 비어 있습니다.");
        BitgetApi.ContractLimits lim = contractLimits(keys, symbol);
        boolean hedge = "hedge_mode".equalsIgnoreCase(body.optString("posMode", ""));
        String sideParam = body.optString("side", "buy");
        boolean buy = "buy".equalsIgnoreCase(sideParam);
        String orderType = body.optString("orderType", "market");
        String sizeRaw = body.optString("size", body.optString("quantity", ""));
        double price = num(body.optString("price", "0"));
        double mark = lastPriceCached(keys, symbol);
        if (!(mark > 0)) mark = price;

        String qty = lim == null ? sizeRaw : floorToStep(num(sizeRaw), lim.volumePlace, lim.sizeMultiplier);
        if (qty.isEmpty() || !(num(qty) > 0)) {
            throw new ApiException("guard:size", "주문 수량이 거래소 수량 단위보다 작습니다 — 리스크 %를 키워 주세요.");
        }
        if (lim != null && lim.minTradeNum > 0 && num(qty) < lim.minTradeNum) {
            throw new ApiException("guard:size", "주문 수량이 최소 거래 수량보다 작습니다 — 리스크 %를 키워 주세요.");
        }
        if (lim != null && lim.minTradeUSDT > 0 && mark > 0 && num(qty) * mark < lim.minTradeUSDT) {
            throw new ApiException("guard:notional", String.format(Locale.US,
                    "주문 금액이 바이낸스 최소 주문 금액(%.0f USDT)에 못 미칩니다 — 리스크 %%를 키워 주세요.", lim.minTradeUSDT));
        }

        JSONObject params = new JSONObject();
        params.put("symbol", symbol);
        params.put("side", buy ? "BUY" : "SELL");
        params.put("quantity", qty);
        if ("limit".equalsIgnoreCase(orderType)) {
            params.put("type", "LIMIT");
            params.put("timeInForce", "GTC");
            params.put("price", priceText(price, lim));
        } else {
            params.put("type", "MARKET");
        }
        if (hedge) params.put("positionSide", buy ? "LONG" : "SHORT");
        String clientOid = body.optString("clientOid", "");
        if (!clientOid.isEmpty()) params.put("newClientOrderId", clientOid(clientOid));

        JSONObject res = request(keys, "POST", "/fapi/v1/order", params);
        JSONObject out = new JSONObject();
        out.put("orderId", res.optString("orderId", ""));
        out.put("clientOid", res.optString("clientOrderId", clientOid));

        // TP/SL — 진입 후 closePosition 주문 두 개. 실패해도 진입은 살리고 사유를 남긴다.
        JSONArray recovery = new JSONArray();
        String tp = body.optString("presetStopSurplusPrice", "");
        String sl = body.optString("presetStopLossPrice", "");
        if (!tp.isEmpty()) {
            try {
                placeCloseTriggerOrder(keys, symbol, buy, "TAKE_PROFIT_MARKET", tp, hedge, clientOid + "tp");
            } catch (Exception e) {
                recovery.put("목표가 주문 실패 — " + friendly(e));
            }
        }
        if (!sl.isEmpty()) {
            try {
                placeCloseTriggerOrder(keys, symbol, buy, "STOP_MARKET", sl, hedge, clientOid + "sl");
            } catch (Exception e) {
                recovery.put("손절가 주문 실패 — " + friendly(e));
            }
        }
        out.put("recovery", recovery);
        return out;
    }

    /** TP/SL — 포지션 전체를 닫는 조건부 주문(closePosition=true). */
    private static void placeCloseTriggerOrder(
            Keys keys, String symbol, boolean entryBuy, String type, String stopPrice, boolean hedge, String oid)
            throws Exception {
        BitgetApi.ContractLimits lim = contractLimits(keys, symbol);
        JSONObject params = new JSONObject();
        params.put("symbol", symbol);
        // 진입이 BUY(롱)면 청산은 SELL
        params.put("side", entryBuy ? "SELL" : "BUY");
        params.put("type", type);
        params.put("stopPrice", priceText(num(stopPrice), lim));
        params.put("closePosition", "true");
        params.put("workingType", "MARK_PRICE");
        if (hedge) params.put("positionSide", entryBuy ? "LONG" : "SHORT");
        String cid = clientOid(oid == null || oid.isEmpty() ? "cota" + System.currentTimeMillis() : oid);
        params.put("newClientOrderId", cid);
        try {
            request(keys, "POST", "/fapi/v1/order", params);
        } catch (ApiException e) {
            // -2021(즉시 체결) — 현재가 기준으로 이미 지난 가격이면 손절/목표를 지금가에서 0.2% 여유로 다시 건다.
            if ("-2021".equals(e.code)) {
                double mark = lastPriceCached(keys, symbol);
                if (mark > 0 && lim != null) {
                    double adjusted = "TAKE_PROFIT_MARKET".equals(type)
                            ? (entryBuy ? mark * 1.002 : mark * 0.998)
                            : (entryBuy ? mark * 0.998 : mark * 1.002);
                    params.put("stopPrice", priceText(adjusted, lim));
                    request(keys, "POST", "/fapi/v1/order", params);
                    return; // 여유를 두고 다시 걸었다 — 진입은 그대로 유효하다
                }
            }
            throw e;
        }
    }

    /**
     * 포지션 시장가 청산.
     *  · 단방향: 반대 side + reduceOnly=true
     *  · 헤지: 반대 side + positionSide(대상 포지션 방향) — reduceOnly 는 보내지 않는다.
     */
    public static JSONObject closePosition(
            Keys keys, String symbol, String holdSide, String size, String posMode, Double price, String clientOid)
            throws Exception {
        boolean longSide = !"short".equalsIgnoreCase(holdSide);
        boolean hedge = "hedge_mode".equalsIgnoreCase(posMode);
        BitgetApi.ContractLimits lim = contractLimits(keys, symbol);
        String qty = size == null ? "" : (lim == null ? size : floorToStep(num(size), lim.volumePlace, lim.sizeMultiplier));
        if (qty.isEmpty() || !(num(qty) > 0)) {
            throw new ApiException("guard:size", "청산 수량이 비어 있습니다.");
        }
        JSONObject params = new JSONObject();
        params.put("symbol", symbol);
        params.put("side", longSide ? "SELL" : "BUY");
        params.put("type", "MARKET");
        params.put("quantity", qty);
        if (hedge) {
            params.put("positionSide", longSide ? "LONG" : "SHORT");
        } else {
            params.put("reduceOnly", "true");
        }
        if (clientOid != null && !clientOid.isEmpty()) params.put("newClientOrderId", clientOid(clientOid));
        JSONObject res = request(keys, "POST", "/fapi/v1/order", params);
        JSONObject out = new JSONObject();
        out.put("orderId", res.optString("orderId", ""));
        out.put("clientOid", res.optString("clientOrderId", ""));
        return out;
    }

    /* ------------------------------------------------------------------ *
     * 계약 단위 · 시세 · 캔들
     * ------------------------------------------------------------------ */

    private static void loadExchangeInfo(Keys keys) {
        String base = keys == null ? BASE : keys.base();
        Object[] cached = INFO.get(base);
        long now = System.currentTimeMillis();
        if (cached != null && now - (Long) cached[1] < INFO_TTL_MS) return;
        Long failedAt = INFO_FAILED_AT.get(base);
        if (failedAt != null && now - failedAt < INFO_FAIL_TTL_MS) return;
        try {
            JSONObject info = publicGet(keys, "/fapi/v1/exchangeInfo");
            JSONArray symbols = info.optJSONArray("symbols");
            if (symbols == null) throw new Exception("symbols 없음");
            INFO.put(base, new Object[]{symbols, now});
            INFO_FAILED_AT.remove(base);
            LIMITS.clear();
        } catch (Exception e) {
            INFO_FAILED_AT.put(base, now);
        }
    }

    /** 종목 계약 단위 — exchangeInfo 캐시에서. 실패하면 null */
    public static BitgetApi.ContractLimits contractLimits(Keys keys, String symbol) {
        if (symbol == null || symbol.isEmpty()) return null;
        String key = (keys == null ? BASE : keys.base()) + "|" + symbol;
        BitgetApi.ContractLimits cached = LIMITS.get(key);
        if (cached != null) return cached;
        loadExchangeInfo(keys);
        Object[] info = INFO.get(keys == null ? BASE : keys.base());
        if (info == null) return null;
        JSONArray symbols = (JSONArray) info[0];
        for (int i = 0; i < symbols.length(); i++) {
            JSONObject row = symbols.optJSONObject(i);
            if (row == null) continue;
            if (!symbol.equalsIgnoreCase(row.optString("symbol", ""))) continue;
            if (!"TRADING".equalsIgnoreCase(row.optString("status", "TRADING"))) {
                // 상장폐지·정지 종목 — 거래소가 거절하므로 감시에서 제외한다
                return null;
            }
            int pricePlace = row.optInt("pricePrecision", 2);
            int volumePlace = row.optInt("quantityPrecision", 0);
            double minQty = 0;
            double minNotional = 0;
            JSONArray filters = row.optJSONArray("filters");
            if (filters != null) {
                for (int j = 0; j < filters.length(); j++) {
                    JSONObject f = filters.optJSONObject(j);
                    if (f == null) continue;
                    String type = f.optString("filterType", "");
                    if ("PRICE_FILTER".equals(type)) {
                        int decimals = decimalsOf(f.optString("tickSize", ""));
                        if (decimals >= 0) pricePlace = decimals;
                    } else if ("LOT_SIZE".equals(type)) {
                        int decimals = decimalsOf(f.optString("stepSize", ""));
                        if (decimals >= 0) volumePlace = decimals;
                        minQty = num(f.optString("minQty", "0"));
                    } else if ("MIN_NOTIONAL".equals(type)) {
                        minNotional = num(f.optString("notional", f.optString("minNotional", "0")));
                    }
                }
            }
            BitgetApi.ContractLimits out = new BitgetApi.ContractLimits(
                    Math.max(0, Math.min(8, pricePlace)),
                    1,
                    Math.max(0, Math.min(8, volumePlace)),
                    minQty,
                    minNotional > 0 ? minNotional : 5,
                    0,
                    125);
            LIMITS.put(key, out);
            return out;
        }
        return null;
    }

    /** `0.01000000` → 2 · `1` → 0 · 숫자가 아니면 -1 */
    static int decimalsOf(String value) {
        if (value == null) return -1;
        String v = value.trim();
        if (v.isEmpty()) return -1;
        String plain;
        try {
            plain = new java.math.BigDecimal(v).stripTrailingZeros().toPlainString();
        } catch (Exception e) {
            return -1;
        }
        int dot = plain.indexOf('.');
        return dot < 0 ? 0 : Math.min(8, plain.length() - dot - 1);
    }

    /** 가격 → 호가 단위 자리수로 반올림한 문자열 */
    public static String priceText(double price, BitgetApi.ContractLimits lim) {
        if (!(price > 0)) return "";
        int place = lim == null ? 8 : Math.max(0, Math.min(8, lim.pricePlace));
        return String.format(Locale.US, "%." + place + "f", price);
    }

    /** 수량 → 계약 수량 단위로 내림(지수 표기 없이) */
    public static String floorToStep(double qty, int volumePlace, double sizeMultiplier) {
        return QtyStep.floor(qty, volumePlace, sizeMultiplier);
    }

    public static double lastPrice(Keys keys, String symbol) throws Exception {
        JSONObject res = publicGet(keys, "/fapi/v1/ticker/price?symbol=" + encode(symbol));
        return num(res.optString("price", "0"));
    }

    public static double lastPriceCached(Keys keys, String symbol) {
        if (symbol == null || symbol.isEmpty()) return 0;
        String key = (keys == null ? BASE : keys.base()) + "|" + symbol;
        double[] cached = QUOTE.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && now - (long) cached[1] < QUOTE_TTL_MS) return cached[0];
        try {
            double price = lastPrice(keys, symbol);
            if (price > 0) QUOTE.put(key, new double[]{price, now});
            return price;
        } catch (Exception e) {
            return cached == null ? 0 : cached[0];
        }
    }

    /** 마감된 캔들(오래된 → 최신) — 각 행 {open, high, low, close}. 조기 손절 판단용. */
    public static double[][] candlesClosed(Keys keys, String symbol, String interval, int limit, long barMs) {
        if (symbol == null || symbol.isEmpty()) return new double[0][];
        String key = (keys == null ? BASE : keys.base()) + "|" + symbol + "|" + interval + "|" + limit;
        long now = System.currentTimeMillis();
        Object[] cached = CANDLE.get(key);
        if (cached != null && now - (Long) cached[1] < CANDLE_TTL_MS) return (double[][]) cached[0];
        try {
            String path = "/fapi/v1/klines?symbol=" + encode(symbol) + "&interval=" + encode(interval) + "&limit=" + limit;
            HttpURLConnection conn = (HttpURLConnection) new URL((keys == null ? BASE : keys.base()) + path).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "COTA-Android");
            int status = conn.getResponseCode();
            String text = readBody(conn, status);
            if (status >= 400) return cached == null ? new double[0][] : (double[][]) cached[0];
            JSONArray arr = new JSONArray(text);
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
            CANDLE.put(key, new Object[]{out, now});
            return out;
        } catch (Exception e) {
            return cached == null ? new double[0][] : (double[][]) cached[0];
        }
    }

    /* ------------------------------------------------------------------ *
     * 도우미
     * ------------------------------------------------------------------ */

    /** 바이낸스 newClientOrderId — 영숫자·-·_ 만, 36자 이내 */
    public static String clientOid(String raw) {
        String cleaned = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_-]", "");
        if (cleaned.isEmpty()) cleaned = "cota" + System.currentTimeMillis();
        return cleaned.length() > 36 ? cleaned.substring(0, 36) : cleaned;
    }

    public static String maskKey(String key) {
        if (key == null || key.isEmpty()) return "";
        if (key.length() <= 8) return key.charAt(0) + "••••" + key.charAt(key.length() - 1);
        return key.substring(0, 4) + "••••••••" + key.substring(key.length() - 4);
    }

    public static double num(String value) {
        try {
            return Double.parseDouble(value == null ? "0" : value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String friendly(Exception e) {
        if (e instanceof ApiException) return ((ApiException) e).friendly();
        return e.getMessage() == null ? "알 수 없는 오류" : e.getMessage();
    }
}
