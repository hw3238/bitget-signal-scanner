package com.hw3238.bitgetscanner;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 🤖 자동매매 저장소 — 앱 전용 SharedPreferences(MODE_PRIVATE). (v1.6.0: 거래소별 분리)
 *
 *  · API Key / Secret / Passphrase : 웹뷰(JS)로 원문이 나가지 않는다. 화면에는 마스킹만.
 *  · 설정 · 감시 목록 · 로그 · 중복 진입 키 · 하루 손실 기준선 : 서비스가 앱이 꺼져 있어도 이어 쓴다.
 *  · **거래소별 분리** — 비트겟 키·상태와 바이낸스 키·상태가 서로 덮어쓰지 않는다.
 *      비트겟은 기존 키 이름(`api_key` …)을 그대로 써서 업데이트해도 설정·기록이 살아 있고,
 *      바이낸스는 `binance_` 접두어를 붙인다.
 *  · `active_exchange` — 감시 서비스가 지금 어느 거래소 계좌를 보는지.
 *  · 외부 서버 전송 없음 — 기기 안에만 남는다.
 */
public final class AutoTradeStore {

    public static final String BITGET = "bitget";
    public static final String BINANCE = "binance";

    private static final String PREFS = "cota_autotrade";

    /** 지금 감시 중인 거래소 — 서비스가 이 값을 읽어 API 를 고른다 */
    private static final String K_ACTIVE = "active_exchange";

    private static final String K_APIKEY = "api_key";
    private static final String K_SECRET = "secret";
    private static final String K_PASSPHRASE = "passphrase";
    private static final String K_DEMO = "demo";
    private static final String K_SAVED_AT = "saved_at";

    private static final String K_CONFIG = "config";
    private static final String K_PLANS = "plans";
    /** 조기 손절 판단용 — 웹이 넘긴 진행 중 시그널의 최소 정보(종목·방향·시각) */
    private static final String K_EXIT_SIGNALS = "exit_signals";
    private static final String K_LOG = "log";
    private static final String K_TRADED = "traded_keys";
    private static final String K_DAY = "day_key";
    private static final String K_DAY_EQUITY = "day_start_equity";
    private static final String K_DAILY_LOCKED = "daily_locked";
    private static final String K_RUNNING = "service_running";
    /** 서비스가 쓰고 있는 거래소 — running 과 함께 서비스 전체 상태 */
    private static final String K_RUNNING_EXCHANGE = "service_exchange";
    private static final String K_LAST_TICK = "last_tick";
    private static final String K_EQUITY = "last_equity";
    /** 가용 잔고 · 미실현 손익 — 웹이 서비스 없이도 최신 값을 읽도록 스냅숏에 함께 저장(v1.5.4) */
    private static final String K_AVAILABLE = "last_available";
    private static final String K_UNREALIZED = "last_unrealized";
    private static final String K_POSITIONS = "last_positions";
    /** 마지막으로 판별된 비트겟 계정 종류 — "uta" / "classic" / "" (아직 모름) */
    private static final String K_ACCOUNT_MODE = "account_mode";
    /** 오늘 거래소가 거부한 종목(상장폐지·Demo 미지원·거래 제한) — 같은 실패를 반복하지 않는다(v1.5.5) */
    private static final String K_SKIP = "skip_symbols";
    /** 진입 성공 시 저장하는 포지션 목표/손절 — 감시 목록이 아닌 포지션도 반익절 판단에 쓴다(v1.5.6) */
    private static final String K_TARGETS = "position_targets";
    /** 50% 반익절을 마친 포지션 키(`SYMBOL|side`) — 중복 실행 방지(v1.5.6) */
    private static final String K_PARTIAL = "partial_tp_done";

    private static final int LOG_LIMIT = 40;
    private static final int TRADED_LIMIT = 200;
    private static final int TARGET_LIMIT = 40;
    private static final int PARTIAL_LIMIT = 60;

    private AutoTradeStore() {}

    /** 한국 시간 기준 오늘 날짜(YYYY-MM-DD) — 거래소·사용자 모두 KST로 하루를 끊는다. */
    public static String todayKst() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Seoul"));
        return fmt.format(new Date());
    }

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 거래소 키 이름 — 바이낸스만 `binance_` 접두어, 비트겟은 기존 이름 그대로(하위 호환). */
    static String key(String exchange, String base) {
        return BINANCE.equals(normalizeExchange(exchange)) ? "binance_" + base : base;
    }

    public static String normalizeExchange(String exchange) {
        return BINANCE.equalsIgnoreCase(exchange == null ? "" : exchange.trim()) ? BINANCE : BITGET;
    }

    /** 지금 감시 중인 거래소 */
    public static String activeExchange(Context context) {
        String value = prefs(context).getString(K_ACTIVE, BITGET);
        return normalizeExchange(value);
    }

    public static void setActiveExchange(Context context, String exchange) {
        prefs(context).edit().putString(K_ACTIVE, normalizeExchange(exchange)).apply();
    }

    /* ---------------- 키 ---------------- */

    public static void saveKeys(Context context, String apiKey, String secret, String passphrase, boolean demo) {
        saveKeys(context, activeExchange(context), apiKey, secret, passphrase, demo);
    }

    public static void saveKeys(
            Context context, String exchange, String apiKey, String secret, String passphrase, boolean demo) {
        String ex = normalizeExchange(exchange);
        prefs(context)
            .edit()
            .putString(key(ex, K_APIKEY), apiKey == null ? "" : apiKey.trim())
            .putString(key(ex, K_SECRET), secret == null ? "" : secret.trim())
            .putString(key(ex, K_PASSPHRASE), passphrase == null ? "" : passphrase.trim())
            .putBoolean(key(ex, K_DEMO), demo)
            .putLong(key(ex, K_SAVED_AT), System.currentTimeMillis())
            .putString(K_ACTIVE, ex)
            .apply();
    }

    /** 비트겟 키 — Key·Secret·Passphrase 세 값이 모두 있어야 한다. */
    public static BitgetApi.Keys keys(Context context) {
        return keys(context, BITGET);
    }

    public static BitgetApi.Keys keys(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        SharedPreferences p = prefs(context);
        String apiKey = p.getString(key(ex, K_APIKEY), "");
        String secret = p.getString(key(ex, K_SECRET), "");
        if (apiKey == null || apiKey.isEmpty() || secret == null || secret.isEmpty()) return null;
        boolean demo = p.getBoolean(key(ex, K_DEMO), true);
        if (BINANCE.equals(ex)) return new BitgetApi.Keys(apiKey, secret, "", demo);
        String pass = p.getString(key(ex, K_PASSPHRASE), "");
        if (pass == null || pass.isEmpty()) return null;
        return new BitgetApi.Keys(apiKey, secret, pass, demo);
    }

    /** 바이낸스 키 — Passphrase 없음(Key + Secret). */
    public static BinanceApi.Keys binanceKeys(Context context) {
        SharedPreferences p = prefs(context);
        String apiKey = p.getString(key(BINANCE, K_APIKEY), "");
        String secret = p.getString(key(BINANCE, K_SECRET), "");
        if (apiKey == null || apiKey.isEmpty() || secret == null || secret.isEmpty()) return null;
        return new BinanceApi.Keys(apiKey, secret, p.getBoolean(key(BINANCE, K_DEMO), true));
    }

    public static boolean hasKeys(Context context) {
        return hasKeys(context, activeExchange(context));
    }

    public static boolean hasKeys(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        if (BINANCE.equals(ex)) {
            BinanceApi.Keys k = binanceKeys(context);
            return k != null && k.complete();
        }
        BitgetApi.Keys k = keys(context, BITGET);
        return k != null && k.complete();
    }

    public static void clearKeys(Context context) {
        clearKeys(context, activeExchange(context));
    }

    public static void clearKeys(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        SharedPreferences.Editor edit = prefs(context)
            .edit()
            .remove(key(ex, K_APIKEY))
            .remove(key(ex, K_SECRET))
            .remove(key(ex, K_PASSPHRASE))
            .remove(key(ex, K_DEMO))
            .remove(key(ex, K_SAVED_AT))
            .remove(key(ex, K_ACCOUNT_MODE))
            .remove(key(ex, K_TARGETS))
            .remove(key(ex, K_PARTIAL));
        // 이 거래소의 감시 서비스가 돌고 있었다면 함께 멈춘다.
        if (ex.equals(runningExchange(context))) {
            edit.putBoolean(K_RUNNING, false);
        }
        edit.apply();
    }

    /**
     * JS로 돌려주는 키 상태 — 원문 없이 마스킹만.
     *  · hasKeys: 비트겟은 Key·Secret·Passphrase, 바이낸스는 Key·Secret 두 값.
     *  · passphraseSet 은 화면의 `Passphrase: —` 오판을 막기 위해 저장 여부를 그대로 알린다.
     */
    public static JSONObject keyState(Context context) {
        return keyState(context, activeExchange(context));
    }

    public static JSONObject keyState(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        SharedPreferences p = prefs(context);
        String apiKey = p.getString(key(ex, K_APIKEY), "");
        String secret = p.getString(key(ex, K_SECRET), "");
        String passphrase = p.getString(key(ex, K_PASSPHRASE), "");
        boolean keySet = apiKey != null && !apiKey.isEmpty();
        boolean secretSet = secret != null && !secret.isEmpty();
        boolean passphraseSet = passphrase != null && !passphrase.isEmpty();
        boolean complete = keySet && secretSet && (BINANCE.equals(ex) || passphraseSet);
        JSONObject out = new JSONObject();
        try {
            out.put("hasKeys", complete);
            out.put("exchange", ex);
            out.put("demo", p.getBoolean(key(ex, K_DEMO), true));
            out.put("apiKeyMasked", BINANCE.equals(ex) ? BinanceApi.maskKey(apiKey == null ? "" : apiKey) : BitgetApi.maskKey(apiKey == null ? "" : apiKey));
            out.put("secretSet", secretSet);
            out.put("passphraseSet", passphraseSet);
            out.put("accountMode", p.getString(key(ex, K_ACCOUNT_MODE), "unknown"));
            out.put("savedAt", p.getLong(key(ex, K_SAVED_AT), 0));
        } catch (Exception ignored) {}
        return out;
    }

    /* ---------------- 계정 종류(비트겟) ---------------- */

    public static String accountMode(Context context) {
        String mode = prefs(context).getString(key(BITGET, K_ACCOUNT_MODE), "unknown");
        return mode == null || mode.isEmpty() ? "unknown" : mode;
    }

    public static void setAccountMode(Context context, String mode) {
        String value = mode == null ? "unknown" : mode;
        if (value.equals(accountMode(context))) return;
        prefs(context).edit().putString(key(BITGET, K_ACCOUNT_MODE), value).apply();
    }

    public static boolean isDemo(Context context) {
        return isDemo(context, activeExchange(context));
    }

    public static boolean isDemo(Context context, String exchange) {
        return prefs(context).getBoolean(key(normalizeExchange(exchange), K_DEMO), true);
    }

    /* ---------------- 설정 ---------------- */

    public static JSONObject config(Context context) {
        return config(context, activeExchange(context));
    }

    public static JSONObject config(Context context, String exchange) {
        String raw = prefs(context).getString(key(exchange, K_CONFIG), "");
        try {
            if (raw != null && !raw.isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) {}
        JSONObject fallback = new JSONObject();
        try {
            fallback.put("enabled", false);
            fallback.put("mode", "demo");
            fallback.put("autoEntry", true);
            fallback.put("riskPct", 1.5);
            fallback.put("maxPositions", 2);
            fallback.put("dailyLossPct", 4.5);
            fallback.put("symbols", "crypto");
            fallback.put("minWinRate", 45);
            fallback.put("minRR", 1.2);
            fallback.put("maxLeverage", 0);
            fallback.put("intervalSec", 60);
            fallback.put("entryTtlMin", 240);
            fallback.put("earlyStop", true);
            fallback.put("partialTp", true);
        } catch (Exception ignored) {}
        return fallback;
    }

    public static void saveConfig(Context context, JSONObject config) {
        saveConfig(context, activeExchange(context), config);
    }

    public static void saveConfig(Context context, String exchange, JSONObject config) {
        if (config == null) return;
        prefs(context).edit().putString(key(exchange, K_CONFIG), config.toString()).apply();
    }

    /* ---------------- 감시 목록 ---------------- */

    public static JSONArray plans(Context context) {
        return plans(context, activeExchange(context));
    }

    public static JSONArray plans(Context context, String exchange) {
        return array(prefs(context).getString(key(exchange, K_PLANS), ""));
    }

    public static void savePlans(Context context, JSONArray plans) {
        savePlans(context, activeExchange(context), plans);
    }

    public static void savePlans(Context context, String exchange, JSONArray plans) {
        prefs(context).edit().putString(key(exchange, K_PLANS), plans == null ? "[]" : plans.toString()).apply();
    }

    /** 진행 중 시그널(조기 손절 판단용) — 최대 40건만 보관한다. */
    public static JSONArray exitSignals(Context context) {
        return exitSignals(context, activeExchange(context));
    }

    public static JSONArray exitSignals(Context context, String exchange) {
        return array(prefs(context).getString(key(exchange, K_EXIT_SIGNALS), ""));
    }

    public static void saveExitSignals(Context context, JSONArray signals) {
        saveExitSignals(context, activeExchange(context), signals);
    }

    public static void saveExitSignals(Context context, String exchange, JSONArray signals) {
        JSONArray next = new JSONArray();
        if (signals != null) {
            for (int i = 0; i < signals.length() && next.length() < 40; i++) next.put(signals.opt(i));
        }
        prefs(context).edit().putString(key(exchange, K_EXIT_SIGNALS), next.toString()).apply();
    }

    /* ---------------- 중복 진입 키 ---------------- */

    public static JSONArray tradedKeys(Context context) {
        return tradedKeys(context, activeExchange(context));
    }

    public static JSONArray tradedKeys(Context context, String exchange) {
        return array(prefs(context).getString(key(exchange, K_TRADED), ""));
    }

    public static boolean alreadyTraded(Context context, String keyValue) {
        return alreadyTraded(context, activeExchange(context), keyValue);
    }

    public static boolean alreadyTraded(Context context, String exchange, String keyValue) {
        JSONArray arr = tradedKeys(context, exchange);
        for (int i = 0; i < arr.length(); i++) {
            if (keyValue.equals(arr.optString(i))) return true;
        }
        return false;
    }

    public static void markTraded(Context context, String keyValue) {
        markTraded(context, activeExchange(context), keyValue);
    }

    public static void markTraded(Context context, String exchange, String keyValue) {
        JSONArray arr = tradedKeys(context, exchange);
        if (alreadyTraded(context, exchange, keyValue)) return;
        JSONArray next = new JSONArray();
        next.put(keyValue);
        for (int i = 0; i < arr.length() && next.length() < TRADED_LIMIT; i++) next.put(arr.opt(i));
        prefs(context).edit().putString(key(exchange, K_TRADED), next.toString()).apply();
    }

    /** KST 날짜가 바뀌면 중복 키만 초기화한다. */
    public static void clearTraded(Context context) {
        clearTraded(context, activeExchange(context));
    }

    public static void clearTraded(Context context, String exchange) {
        prefs(context).edit().putString(key(exchange, K_TRADED), "[]").apply();
    }

    /* ---------------- 로그 ---------------- */

    public static JSONArray logs(Context context) {
        return logs(context, activeExchange(context));
    }

    public static JSONArray logs(Context context, String exchange) {
        return array(prefs(context).getString(key(exchange, K_LOG), ""));
    }

    public static void addLog(Context context, String level, String text) {
        addLog(context, activeExchange(context), level, text);
    }

    public static void addLog(Context context, String exchange, String level, String text) {
        String ex = normalizeExchange(exchange);
        JSONArray prev = logs(context, ex);
        JSONArray next = new JSONArray();
        try {
            JSONObject item = new JSONObject();
            item.put("at", System.currentTimeMillis());
            item.put("level", level == null ? "info" : level);
            item.put("text", text == null ? "" : text);
            next.put(item);
            for (int i = 0; i < prev.length() && next.length() < LOG_LIMIT; i++) next.put(prev.opt(i));
        } catch (Exception ignored) {}
        prefs(context).edit().putString(key(ex, K_LOG), next.toString()).apply();
    }

    public static void clearLog(Context context) {
        clearLog(context, activeExchange(context));
    }

    public static void clearLog(Context context, String exchange) {
        prefs(context).edit().putString(key(exchange, K_LOG), "[]").apply();
    }

    /* ---------------- 하루 손실 상태 ---------------- */

    public static String dayKey(Context context) {
        return dayKey(context, activeExchange(context));
    }

    public static String dayKey(Context context, String exchange) {
        return prefs(context).getString(key(exchange, K_DAY), "");
    }

    public static double dayStartEquity(Context context) {
        return dayStartEquity(context, activeExchange(context));
    }

    public static double dayStartEquity(Context context, String exchange) {
        return readDouble(context, key(exchange, K_DAY_EQUITY));
    }

    /**
     * 저장 타입이 String/Number 어느 쪽이어도 double 로 읽는다.
     * (SharedPreferences 에 float/int 로 쓰인 옛 스냅숏과 문자열로 쓴 새 값이 섞여도 죽지 않게)
     */
    private static double readDouble(Context context, String keyName) {
        try {
            Object value = prefs(context).getAll().get(keyName);
            if (value instanceof String) {
                String raw = ((String) value).trim();
                if (!raw.isEmpty()) return Double.parseDouble(raw);
            } else if (value instanceof Number) {
                return ((Number) value).doubleValue();
            }
        } catch (Exception ignored) {
            /* 읽지 못하면 0 — 다음 주기에 다시 잡힌다 */
        }
        return 0;
    }

    /** 오늘 손실 한도 초기화 — 지금 잔고를 오늘의 기준선으로 다시 잡고 잠금을 푼다(v1.5.4). */
    public static void resetDaily(Context context, double equity) {
        resetDaily(context, activeExchange(context), equity);
    }

    public static void resetDaily(Context context, String exchange, double equity) {
        String ex = normalizeExchange(exchange);
        prefs(context)
            .edit()
            .putString(key(ex, K_DAY), todayKst())
            .putString(key(ex, K_DAY_EQUITY), String.format(Locale.US, "%.4f", equity))
            .putBoolean(key(ex, K_DAILY_LOCKED), false)
            .apply();
    }

    /**
     * 기준선 비우기 — 계좌(키)가 바뀌었거나 키를 지웠을 때.
     * 옛 계좌의 기준선이 남아 있으면 새 계좌의 작은 잔고가 −90% 손실로 보여 첫 진입과 동시에 잠긴다(v1.5.4).
     */
    public static void clearDayBaseline(Context context) {
        clearDayBaseline(context, activeExchange(context));
    }

    public static void clearDayBaseline(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        prefs(context)
            .edit()
            .putString(key(ex, K_DAY), "")
            .putString(key(ex, K_DAY_EQUITY), "0.0000")
            .putBoolean(key(ex, K_DAILY_LOCKED), false)
            .apply();
    }

    public static void setDay(Context context, String dayKey, double equity) {
        setDay(context, activeExchange(context), dayKey, equity);
    }

    public static void setDay(Context context, String exchange, String dayKey, double equity) {
        String ex = normalizeExchange(exchange);
        prefs(context)
            .edit()
            .putString(key(ex, K_DAY), dayKey)
            .putString(key(ex, K_DAY_EQUITY), String.format(Locale.US, "%.4f", equity))
            .apply();
    }

    public static boolean dailyLocked(Context context) {
        return dailyLocked(context, activeExchange(context));
    }

    public static boolean dailyLocked(Context context, String exchange) {
        return prefs(context).getBoolean(key(exchange, K_DAILY_LOCKED), false);
    }

    public static void setDailyLocked(Context context, boolean locked) {
        setDailyLocked(context, activeExchange(context), locked);
    }

    public static void setDailyLocked(Context context, String exchange, boolean locked) {
        prefs(context).edit().putBoolean(key(exchange, K_DAILY_LOCKED), locked).apply();
    }

    /* ---------------- 포지션 목표 · 50% 반익절 (v1.5.6) ---------------- */

    /**
     * 진입 성공 시 그 포지션의 목표가·손절가를 저장한다.
     *  · 감시 목록(plans)은 체결되면 사라지므로, 체결 뒤의 반익절 판단은 이 기록을 참고한다.
     *  · 거래소 포지션에 TP/SL 이 남아 있으면 그 값을 우선 쓰고, 비어 있을 때 이 기록을 쓴다.
     *  · 바이낸스는 positionRisk 에 TP/SL 이 없어 이 기록이 사실상 유일한 근거다.
     */
    public static void savePositionTarget(Context context, String posKey, double entry, double target, double stop) {
        savePositionTarget(context, activeExchange(context), posKey, entry, target, stop);
    }

    public static void savePositionTarget(
            Context context, String exchange, String posKey, double entry, double target, double stop) {
        if (posKey == null || posKey.isEmpty()) return;
        String ex = normalizeExchange(exchange);
        String name = key(ex, K_TARGETS);
        try {
            JSONObject box = new JSONObject(prefs(context).getString(name, "{}"));
            JSONObject row = new JSONObject();
            row.put("entry", entry);
            row.put("target", target);
            row.put("stop", stop);
            row.put("at", System.currentTimeMillis());
            box.put(posKey, row);
            while (box.length() > TARGET_LIMIT) {
                String oldest = null;
                long oldestAt = Long.MAX_VALUE;
                java.util.Iterator<String> it = box.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    long at = box.optJSONObject(k) == null ? 0 : box.optJSONObject(k).optLong("at", 0);
                    if (at < oldestAt) {
                        oldestAt = at;
                        oldest = k;
                    }
                }
                if (oldest == null) break;
                box.remove(oldest);
            }
            prefs(context).edit().putString(name, box.toString()).apply();
        } catch (Exception ignored) {
            /* 저장 실패 — 거래소 포지션 값으로만 판단한다 */
        }
    }

    public static JSONObject positionTarget(Context context, String posKey) {
        return positionTarget(context, activeExchange(context), posKey);
    }

    public static JSONObject positionTarget(Context context, String exchange, String posKey) {
        if (posKey == null || posKey.isEmpty()) return null;
        try {
            JSONObject box = new JSONObject(prefs(context).getString(key(exchange, K_TARGETS), "{}"));
            return box.optJSONObject(posKey);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static JSONArray partialTpDone(Context context) {
        return partialTpDone(context, activeExchange(context));
    }

    public static JSONArray partialTpDone(Context context, String exchange) {
        return array(prefs(context).getString(key(exchange, K_PARTIAL), ""));
    }

    public static boolean isPartialTpDone(Context context, String posKey) {
        return isPartialTpDone(context, activeExchange(context), posKey);
    }

    public static boolean isPartialTpDone(Context context, String exchange, String posKey) {
        if (posKey == null || posKey.isEmpty()) return false;
        JSONArray arr = partialTpDone(context, exchange);
        for (int i = 0; i < arr.length(); i++) {
            if (posKey.equals(arr.optString(i))) return true;
        }
        return false;
    }

    public static void markPartialTpDone(Context context, String posKey) {
        markPartialTpDone(context, activeExchange(context), posKey);
    }

    public static void markPartialTpDone(Context context, String exchange, String posKey) {
        if (posKey == null || posKey.isEmpty() || isPartialTpDone(context, exchange, posKey)) return;
        String ex = normalizeExchange(exchange);
        JSONArray arr = partialTpDone(context, ex);
        JSONArray next = new JSONArray();
        next.put(posKey);
        for (int i = 0; i < arr.length() && next.length() < PARTIAL_LIMIT; i++) next.put(arr.opt(i));
        prefs(context).edit().putString(key(ex, K_PARTIAL), next.toString()).apply();
    }

    /** 지금 살아 있는 포지션 키만 남긴다 — 청산된 포지션의 목표 기록·반익절 완료 표시를 정리한다. */
    public static void retainPositions(Context context, java.util.Set<String> alive) {
        retainPositions(context, activeExchange(context), alive);
    }

    public static void retainPositions(Context context, String exchange, java.util.Set<String> alive) {
        String ex = normalizeExchange(exchange);
        try {
            JSONObject box = new JSONObject(prefs(context).getString(key(ex, K_TARGETS), "{}"));
            JSONObject nextBox = new JSONObject();
            java.util.Iterator<String> it = box.keys();
            boolean changed = false;
            while (it.hasNext()) {
                String k = it.next();
                if (alive != null && alive.contains(k)) nextBox.put(k, box.opt(k));
                else changed = true;
            }
            JSONArray arr = partialTpDone(context, ex);
            JSONArray nextArr = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                String k = arr.optString(i);
                if (alive != null && alive.contains(k)) nextArr.put(k);
                else changed = true;
            }
            if (!changed) return;
            prefs(context)
                .edit()
                .putString(key(ex, K_TARGETS), nextBox.toString())
                .putString(key(ex, K_PARTIAL), nextArr.toString())
                .apply();
        } catch (Exception ignored) {
            /* 정리는 다음 주기에 다시 시도한다 */
        }
    }

    /* ---------------- 서비스 상태 ---------------- */

    public static boolean running(Context context) {
        return prefs(context).getBoolean(K_RUNNING, false);
    }

    /** 서비스가 지금 돌고 있는 거래소 */
    public static String runningExchange(Context context) {
        return normalizeExchange(prefs(context).getString(K_RUNNING_EXCHANGE, BITGET));
    }

    public static void setRunning(Context context, boolean running) {
        SharedPreferences.Editor edit = prefs(context).edit().putBoolean(K_RUNNING, running);
        if (running) edit.putString(K_RUNNING_EXCHANGE, activeExchange(context));
        edit.apply();
    }

    public static void setSnapshot(Context context, long lastTick, double equity, int positions) {
        setSnapshot(context, activeExchange(context), lastTick, equity, lastAvailable(context),
                lastUnrealized(context), positions);
    }

    public static void setSnapshot(
            Context context, long lastTick, double equity, double available, double unrealizedPL, int positions) {
        setSnapshot(context, activeExchange(context), lastTick, equity, available, unrealizedPL, positions);
    }

    /** 잔고 스냅숏 — equity/가용/미실현을 문자열로 저장해 소수 정밀도를 유지한다(v1.5.4). */
    public static void setSnapshot(
            Context context, String exchange, long lastTick, double equity, double available,
            double unrealizedPL, int positions) {
        String ex = normalizeExchange(exchange);
        prefs(context)
            .edit()
            .putLong(key(ex, K_LAST_TICK), lastTick)
            .putString(key(ex, K_EQUITY), String.format(Locale.US, "%.4f", equity))
            .putString(key(ex, K_AVAILABLE), String.format(Locale.US, "%.4f", available))
            .putString(key(ex, K_UNREALIZED), String.format(Locale.US, "%.4f", unrealizedPL))
            .putInt(key(ex, K_POSITIONS), positions)
            .apply();
    }

    public static long lastTick(Context context) {
        return lastTick(context, activeExchange(context));
    }

    public static long lastTick(Context context, String exchange) {
        return prefs(context).getLong(key(exchange, K_LAST_TICK), 0);
    }

    public static double lastEquity(Context context) {
        return lastEquity(context, activeExchange(context));
    }

    public static double lastEquity(Context context, String exchange) {
        return readDouble(context, key(exchange, K_EQUITY));
    }

    public static double lastAvailable(Context context) {
        return lastAvailable(context, activeExchange(context));
    }

    public static double lastAvailable(Context context, String exchange) {
        return readDouble(context, key(exchange, K_AVAILABLE));
    }

    public static double lastUnrealized(Context context) {
        return lastUnrealized(context, activeExchange(context));
    }

    public static double lastUnrealized(Context context, String exchange) {
        return readDouble(context, key(exchange, K_UNREALIZED));
    }

    /**
     * 오늘 제외할 종목 — 거래소가 종목 자체를 거부했을 때 넣는다.
     * 날짜(KST)가 바뀌면 자동으로 비워, 다음 날 새로 판단한다.
     */
    public static boolean isSkippedSymbol(Context context, String symbol) {
        return isSkippedSymbol(context, activeExchange(context), symbol);
    }

    public static boolean isSkippedSymbol(Context context, String exchange, String symbol) {
        if (symbol == null || symbol.isEmpty()) return false;
        try {
            JSONObject box = new JSONObject(prefs(context).getString(key(exchange, K_SKIP), "{}"));
            if (!todayKst().equals(box.optString("day", ""))) return false;
            JSONArray arr = box.optJSONArray("symbols");
            if (arr == null) return false;
            String upper = symbol.toUpperCase(Locale.ROOT);
            for (int i = 0; i < arr.length(); i++) {
                if (upper.equals(arr.optString(i, "").toUpperCase(Locale.ROOT))) return true;
            }
        } catch (Exception ignored) {
            /* 읽을 수 없으면 제외하지 않는다 */
        }
        return false;
    }

    public static void skipSymbol(Context context, String symbol) {
        skipSymbol(context, activeExchange(context), symbol);
    }

    public static void skipSymbol(Context context, String exchange, String symbol) {
        if (symbol == null || symbol.isEmpty()) return;
        String ex = normalizeExchange(exchange);
        String name = key(ex, K_SKIP);
        try {
            String day = todayKst();
            JSONObject box = new JSONObject(prefs(context).getString(name, "{}"));
            JSONArray arr = day.equals(box.optString("day", "")) ? box.optJSONArray("symbols") : null;
            if (arr == null) arr = new JSONArray();
            String upper = symbol.toUpperCase(Locale.ROOT);
            for (int i = 0; i < arr.length(); i++) {
                if (upper.equals(arr.optString(i, "").toUpperCase(Locale.ROOT))) {
                    prefs(context).edit().putString(name, box.toString()).apply();
                    return;
                }
            }
            arr.put(upper);
            JSONObject next = new JSONObject();
            next.put("day", day);
            next.put("symbols", arr);
            prefs(context).edit().putString(name, next.toString()).apply();
        } catch (Exception ignored) {
            /* 저장 실패 — 다음 주기에 다시 시도한다 */
        }
    }

    public static int lastPositions(Context context) {
        return lastPositions(context, activeExchange(context));
    }

    public static int lastPositions(Context context, String exchange) {
        return prefs(context).getInt(key(exchange, K_POSITIONS), 0);
    }

    /** JS에 돌려주는 서비스 상태 */
    public static JSONObject status(Context context) {
        return status(context, activeExchange(context));
    }

    public static JSONObject status(Context context, String exchange) {
        String ex = normalizeExchange(exchange);
        JSONObject out = new JSONObject();
        try {
            JSONObject config = config(context, ex);
            boolean runningHere = running(context) && ex.equals(runningExchange(context));
            out.put("exchange", ex);
            out.put("running", runningHere);
            out.put("service", runningHere);
            // 네이티브 설정의 enabled — 1일 손실 한도로 서비스가 스스로 끈 경우 웹도 같이 꺼진다.
            out.put("enabled", config.optBoolean("enabled", false));
            out.put("mode", isDemo(context, ex) ? "demo" : "live");
            out.put("armed", plans(context, ex).length());
            out.put("openPositions", lastPositions(context, ex));
            out.put("equity", lastEquity(context, ex) > 0 ? lastEquity(context, ex) : JSONObject.NULL);
            out.put("available", lastAvailable(context, ex) > 0 ? lastAvailable(context, ex) : JSONObject.NULL);
            out.put("unrealizedPL", lastUnrealized(context, ex));
            out.put("dailyLocked", dailyLocked(context, ex));
            double start = dayStartEquity(context, ex);
            double eq = lastEquity(context, ex);
            out.put("dailyPnl", start > 0 && eq > 0 ? (eq - start) : 0);
            out.put("dayStartEquity", start > 0 ? start : JSONObject.NULL);
            out.put("dayKey", dayKey(context, ex));
            out.put("lastTickAt", lastTick(context, ex));
            out.put("accountMode", BINANCE.equals(ex) ? "futures" : accountMode(context));
            out.put("riskPct", config.optDouble("riskPct", 1.5));
            out.put("maxPositions", config.optInt("maxPositions", 2));
            out.put("partialTp", config.optBoolean("partialTp", true));
            out.put("partialTpDone", partialTpDone(context, ex));
            out.put("log", logs(context, ex));
        } catch (Exception ignored) {}
        return out;
    }

    private static JSONArray array(String raw) {
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }
}
