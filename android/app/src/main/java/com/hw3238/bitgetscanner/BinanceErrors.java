package com.hw3238.bitgetscanner;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 🟡 바이낸스 USDⓈ-M 선물 오류 → 한글 안내 (v1.6.0).
 *
 * 바이낸스는 `{"code":-2019,"msg":"Margin is insufficient."}` 처럼 **음수 코드**와 영문만 준다.
 * 화면·로그·알림에는 항상 쉬운 한글 설명을 앞세우고 원문 코드를 뒤에 붙인다.
 *
 * 웹(`src/lib/binanceErrors.ts`)과 같은 표를 쓴다 — 두 구현의 코드 목록은
 * `scripts/autotrade-check.ts` 가 고정한다.
 */
public final class BinanceErrors {

    public enum Kind {
        AUTH, CLOCK, SIGNATURE, INSUFFICIENT, MIN_ORDER, QTY, PRICE_TICK, TPSL, SYMBOL,
        LEVERAGE, POSITION_MODE, REDUCE_ONLY, DUPLICATE, RESTRICTED, RATE_LIMIT, RETRY, UNKNOWN
    }

    private static final class Info {
        final Kind kind;
        final String text;

        Info(Kind kind, String text) {
            this.kind = kind;
            this.text = text;
        }
    }

    private static final Map<String, Info> TABLE = new HashMap<>();

    private static void put(String code, Kind kind, String text) {
        TABLE.put(code, new Info(kind, text));
    }

    static {
        /* --- 키·권한 --- */
        put("-2014", Kind.AUTH, "바이낸스 API Key 형식이 올바르지 않습니다 — 키를 다시 복사해 붙여넣어 주세요.");
        put("-2015", Kind.AUTH, "API Key·Secret이 맞지 않거나 IP·선물 권한이 없습니다 — 바이낸스 API 관리에서 선물(Futures) 권한을 켜고 IP 제한을 확인해 주세요.");
        put("-1002", Kind.AUTH, "API 키가 서명되지 않았습니다 — 바이낸스 API 관리에서 키 상태를 확인해 주세요.");
        put("-1099", Kind.AUTH, "API 키가 비활성 상태입니다 — 바이낸스 API 관리에서 다시 활성화해 주세요.");
        put("-2008", Kind.AUTH, "API Key가 올바르지 않습니다 — 바이낸스 API 관리에서 키를 다시 확인해 주세요.");
        put("-2027", Kind.AUTH, "사용할 수 없는 API 키입니다 — 새 키를 발급해 다시 연결해 주세요.");
        /* --- 서명·시간 --- */
        put("-1021", Kind.CLOCK, "휴대폰 시각이 바이낸스 서버와 어긋났습니다 — 설정에서 자동 시간(네트워크 시간)을 켜 주세요.");
        put("-1022", Kind.SIGNATURE, "API 서명이 거절됐습니다 — Secret을 다시 붙여넣어 주세요.");
        put("-1006", Kind.RETRY, "바이낸스 응답을 받지 못했습니다 — 잠시 뒤 자동으로 다시 시도합니다.");
        put("-1001", Kind.RETRY, "바이낸스 연결이 끊겼습니다 — 잠시 뒤 자동으로 다시 시도합니다.");
        put("-1003", Kind.RATE_LIMIT, "요청이 너무 잦습니다 — 감시 주기를 늘리거나 잠시 기다려 주세요.");
        put("-1015", Kind.RATE_LIMIT, "요청 한도를 넘었습니다 — 잠시 기다린 뒤 다시 시도합니다.");
        /* --- 잔고·수량·금액 --- */
        put("-2019", Kind.INSUFFICIENT, "가용 USDT 증거금이 부족합니다 — 리스크 %나 레버리지를 줄여 주세요.");
        put("-2018", Kind.INSUFFICIENT, "지갑 잔고가 부족합니다 — 바이낸스 선물 지갑에 USDT를 넣어 주세요.");
        put("-4164", Kind.MIN_ORDER, "주문 금액이 바이낸스 최소 주문 금액(보통 5 USDT)에 못 미칩니다 — 리스크 %를 키워 주세요.");
        put("-1013", Kind.QTY, "주문 수량·금액이 거래소 필터(LOT_SIZE·MIN_NOTIONAL)와 맞지 않습니다 — COTA가 수량 단위로 다시 맞춥니다.");
        put("-4003", Kind.QTY, "주문 수량이 거래소 최소 거래 수량보다 작습니다 — 리스크 %를 키워 주세요.");
        put("-4005", Kind.QTY, "주문 수량이 한 번에 낼 수 있는 최대 수량을 넘었습니다 — 리스크 %를 줄여 주세요.");
        put("-1111", Kind.PRICE_TICK, "주문 가격·목표가·손절가의 정밀도가 거래소 규칙과 맞지 않습니다 — COTA가 호가 단위로 보정해 다시 시도합니다.");
        put("-4014", Kind.PRICE_TICK, "주문 가격이 거래소 가격 필터를 벗어났습니다 — COTA가 호가 단위로 보정합니다.");
        /* --- 레버리지·증거금 모드 --- */
        put("-4028", Kind.LEVERAGE, "레버리지가 거래소 허용 범위를 벗어났습니다 — 레버리지 상한을 낮춰 주세요.");
        put("-4045", Kind.LEVERAGE, "이 종목의 최대 레버리지를 넘었습니다 — 레버리지 상한을 낮춰 주세요.");
        put("-4046", Kind.RETRY, "증거금 모드가 이미 원하는 값입니다 — COTA가 그대로 진행합니다.");
        put("-4059", Kind.RETRY, "포지션 모드가 이미 원하는 값입니다 — COTA가 그대로 진행합니다.");
        put("-4061", Kind.POSITION_MODE, "주문 방향과 포지션 모드가 맞지 않습니다 — COTA가 계좌 모드에 맞춰 다시 주문합니다.");
        put("-4067", Kind.POSITION_MODE, "포지션 모드(단방향/양방향)가 주문과 맞지 않습니다 — COTA가 다시 판별해 주문합니다.");
        put("-4400", Kind.POSITION_MODE, "주문의 포지션 방향이 계좌 설정과 맞지 않습니다 — COTA가 포지션 방향을 다시 맞춥니다.");
        /* --- TP/SL·주문 형태 --- */
        put("-2021", Kind.TPSL, "목표가/손절가가 현재가에 너무 가까워 즉시 체결될 주문으로 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.");
        put("-2020", Kind.TPSL, "손절가가 이미 지나 버렸습니다 — COTA가 현재가 기준으로 다시 맞춥니다.");
        put("-4131", Kind.TPSL, "목표가/손절가가 현재가와 너무 가까워 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.");
        put("-4509", Kind.TPSL, "목표가(TP)가 이미 지나 버렸습니다 — COTA가 현재가 기준으로 다시 맞춥니다.");
        put("-2022", Kind.REDUCE_ONLY, "축소 전용(reduceOnly) 주문이 거절됐습니다 — 보유 수량과 방향을 다시 확인합니다.");
        put("-2010", Kind.RETRY, "바이낸스가 주문을 거절했습니다 — 잠시 뒤 자동으로 다시 시도합니다.");
        put("-2011", Kind.DUPLICATE, "같은 주문이 이미 처리됐습니다 — 중복 주문을 막았습니다.");
        put("-4116", Kind.DUPLICATE, "중복된 clientOrderId 입니다 — COTA가 새 주문 번호로 다시 시도합니다.");
        /* --- 종목·계좌 --- */
        put("-1121", Kind.SYMBOL, "바이낸스에 없는 종목입니다 — 오늘 감시에서 제외합니다.");
        put("-1125", Kind.RETRY, "바이낸스 세션이 만료됐습니다 — 다시 연결합니다.");
        put("-1102", Kind.RETRY, "필수 파라미터가 빠졌습니다 — COTA가 값을 채워 다시 시도합니다.");
        put("-1100", Kind.RETRY, "허용되지 않는 문자가 포함됐습니다 — COTA가 값을 정리해 다시 시도합니다.");
        put("-1000", Kind.RETRY, "바이낸스 서버가 잠시 응답하지 않습니다 — 잠시 뒤 다시 시도합니다.");
        put("-4104", Kind.SYMBOL, "이 종목은 현재 거래할 수 없습니다 — 오늘 감시에서 제외합니다.");
        put("-4411", Kind.RESTRICTED, "바이낸스가 이 주문을 제한했습니다 — 계정 상태를 확인해 주세요.");
    }

    private static final Pattern INSUFFICIENT = Pattern.compile("(insufficient margin|margin is insufficient)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUTH = Pattern.compile("(invalid api[- ]?key|api-key format|signature)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK = Pattern.compile("timestamp for this request", Pattern.CASE_INSENSITIVE);
    private static final Pattern QTY = Pattern.compile("(quantity|lot size|min ?notional|notional)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE = Pattern.compile("(price filter|tick size|precision)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TPSL = Pattern.compile("(would immediately trigger|take profit|stop price)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MODE = Pattern.compile("(position side|hedge mode|dual side)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REDUCE = Pattern.compile("reduce ?only", Pattern.CASE_INSENSITIVE);
    private static final Pattern RATE = Pattern.compile("(rate limit|too many requests|banned)", Pattern.CASE_INSENSITIVE);

    private static Info rule(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        if (INSUFFICIENT.matcher(raw).find()) return new Info(Kind.INSUFFICIENT, "가용 USDT 증거금이 부족합니다 — 리스크 %나 레버리지를 줄여 주세요.");
        if (AUTH.matcher(raw).find()) return new Info(Kind.AUTH, "API Key·Secret이 맞지 않습니다 — 바이낸스 API 관리에서 키를 다시 확인해 주세요.");
        if (CLOCK.matcher(raw).find()) return new Info(Kind.CLOCK, "휴대폰 시각이 바이낸스 서버와 어긋났습니다 — 설정에서 자동 시간을 켜 주세요.");
        if (QTY.matcher(raw).find()) return new Info(Kind.QTY, "주문 수량·금액이 거래소 규칙과 맞지 않습니다 — COTA가 수량 단위로 다시 맞춥니다.");
        if (PRICE.matcher(raw).find()) return new Info(Kind.PRICE_TICK, "가격의 정밀도가 거래소 규칙과 맞지 않습니다 — COTA가 호가 단위로 보정합니다.");
        if (TPSL.matcher(raw).find()) return new Info(Kind.TPSL, "목표가/손절가가 현재가와 너무 가까워 거절됐습니다 — COTA가 여유를 두고 다시 맞춥니다.");
        if (MODE.matcher(raw).find()) return new Info(Kind.POSITION_MODE, "주문 방향과 포지션 모드가 맞지 않습니다 — COTA가 계좌 모드에 맞춰 다시 주문합니다.");
        if (REDUCE.matcher(raw).find()) return new Info(Kind.REDUCE_ONLY, "축소 전용(reduceOnly) 주문이 거절됐습니다 — 보유 수량과 방향을 다시 확인합니다.");
        if (RATE.matcher(raw).find()) return new Info(Kind.RATE_LIMIT, "요청이 너무 잦습니다 — 감시 주기를 늘리거나 잠시 기다려 주세요.");
        return null;
    }

    /** 코드·원문 → 한글 안내 */
    public static String explain(String code, String rawMessage) {
        String c = code == null ? "" : code.trim();
        Info hit = c.isEmpty() ? null : TABLE.get(c);
        if (hit != null) return hit.text;
        Info fromRaw = rule(rawMessage);
        if (fromRaw != null) return fromRaw.text;
        if (c.startsWith("guard:")) {
            String raw = rawMessage == null ? "" : rawMessage.trim();
            return raw.isEmpty() ? "COTA가 주문 전에 안전 규칙으로 막았습니다." : raw;
        }
        String raw = rawMessage == null ? "" : rawMessage.trim();
        if (raw.isEmpty()) return "거래소가 주문을 거절했습니다(사유 미확인) — 잠시 후 자동으로 다시 시도합니다.";
        return "거래소가 주문을 거절했습니다 — " + raw;
    }

    private static Kind kindOf(String code, String raw) {
        String c = code == null ? "" : code.trim();
        Info hit = c.isEmpty() ? null : TABLE.get(c);
        if (hit != null) return hit.kind;
        Info fromRaw = rule(raw);
        return fromRaw == null ? Kind.UNKNOWN : fromRaw.kind;
    }

    /** 화면·로그 한 줄 — `한글 설명 (코드 -2019 · 원문 …)` */
    public static String format(String code, String rawMessage) {
        String text = explain(code, rawMessage);
        String c = code == null ? "" : code.trim();
        String raw = rawMessage == null ? "" : rawMessage.trim();
        if (c.startsWith("guard:")) return text;
        StringBuilder tail = new StringBuilder();
        if (!c.isEmpty()) tail.append("코드 ").append(c);
        if (!raw.isEmpty() && !text.contains(raw)) {
            if (tail.length() > 0) tail.append(" · ");
            tail.append("원문 ").append(raw);
        }
        return tail.length() == 0 ? text : text + " (" + tail + ")";
    }

    /* ---------------- 자동 복구 분류 ---------------- */

    public static boolean isInsufficient(String code, String raw) {
        return kindOf(code, raw) == Kind.INSUFFICIENT;
    }

    public static boolean isSize(String code, String raw) {
        return kindOf(code, raw) == Kind.QTY || kindOf(code, raw) == Kind.MIN_ORDER;
    }

    public static boolean isPriceTick(String code, String raw) {
        return kindOf(code, raw) == Kind.PRICE_TICK;
    }

    public static boolean isTpSl(String code, String raw) {
        return kindOf(code, raw) == Kind.TPSL;
    }

    public static boolean isSymbolGone(String code, String raw) {
        return kindOf(code, raw) == Kind.SYMBOL;
    }

    public static boolean isRetryable(String code, String raw) {
        Kind kind = kindOf(code, raw);
        return kind == Kind.RETRY || kind == Kind.RATE_LIMIT;
    }

    public static boolean isAuth(String code, String raw) {
        return kindOf(code, raw) == Kind.AUTH || kindOf(code, raw) == Kind.CLOCK || kindOf(code, raw) == Kind.SIGNATURE;
    }
}
