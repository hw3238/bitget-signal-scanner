package com.hw3238.bitgetscanner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 🛡 통합계정(UTA·v3) TP/SL 전략 주문 어댑터 — 순수 계산만 담는다 (v1.7.1).
 *
 * 비트겟은 계정 종류에 따라 TP/SL 계획 주문 API 가 다르다.
 *   · 클래식(v2) : `/api/v2/mix/order/orders-plan-pending` · `modify-tpsl-order` · `place-tpsl-order`
 *   · 통합(v3)   : `/api/v3/trade/unfilled-strategy-orders` · `modify-strategy-order` ·
 *                  `place-strategy-order` · `cancel-strategy-order`
 * v1.7.0 까지는 본절 SL 이동이 v2 만 불렀기 때문에 통합계정에서 조회가 `40085` 로 실패하고
 * **반익절 뒤 본절 이동이 조용히 아무것도 하지 않았다**. 이 클래스가 v3 쪽 모양을 만들고,
 * 실제 요청은 {@link BitgetApi} 가 계정 종류에 맞춰 보낸다.
 *
 * Android·JSON 의존성이 없어 `javac` 단위 검증(`scripts/native/UtaTpslTest.java`)이 가능하다.
 *
 *  ① 조회 응답 한 행에는 `stopLoss` 와 `takeProfit` 이 함께 올 수 있다 → COTA 정규 형식의
 *     `pos_loss` / `pos_profit` **두 행으로 쪼갠다**(트리거가 0·빈 값인 쪽은 만들지 않는다).
 *  ② 등록(place)은 `tpslMode=full`(포지션 전체 손절) · `slTriggerBy=mark` · `slOrderType=market`.
 *     헤지 모드는 `posSide`(long/short)로, 단방향은 `reduceOnly=yes` 로 청산임을 알린다.
 *  ③ 수정(modify)·취소(cancel)는 `orderId` 만 있으면 된다(문서 필수값).
 */
public final class UtaTpsl {

    /** USDT-M 선물 */
    public static final String CATEGORY = "USDT-FUTURES";
    /** 전략 주문 종류 — 익절/손절 */
    public static final String TYPE_TPSL = "tpsl";
    /** 트리거 기준 — 표시(mark) 가격. v2 의 `mark_price` 와 같은 뜻이다. */
    public static final String TRIGGER_BY_MARK = "mark";
    /** 청산 주문 형식 — 시장가 */
    public static final String ORDER_TYPE_MARKET = "market";
    /** 포지션 전체 손절(부분 손절이면 partial + qty) */
    public static final String TPSL_MODE_FULL = "full";

    private UtaTpsl() {}

    /**
     * v3 `unfilled-strategy-orders` 한 행 → COTA 정규 계획 주문 행(0~2개).
     *
     * @param orderId    전략 주문 ID
     * @param posSide    v3 포지션 방향(long/short) — 단방향이면 비어 있을 수 있다
     * @param qty        수량(부분 TP/SL 일 때만 값이 있다)
     * @param stopLoss   손절 트리거 가격 문자열
     * @param takeProfit 익절 트리거 가격 문자열
     * @param marginMode 교차/격리 — 응답에 없으면 빈 문자열
     * @param tpslMode   full/partial — 응답에 없으면 빈 문자열
     */
    public static List<Map<String, String>> plans(
            String orderId,
            String posSide,
            String qty,
            String stopLoss,
            String takeProfit,
            String marginMode,
            String tpslMode) {
        List<Map<String, String>> out = new ArrayList<>();
        String id = trim(orderId);
        String sl = price(stopLoss);
        if (!sl.isEmpty()) out.add(row("pos_loss", sl, id, posSide, qty, marginMode, tpslMode));
        String tp = price(takeProfit);
        if (!tp.isEmpty()) out.add(row("pos_profit", tp, id, posSide, qty, marginMode, tpslMode));
        return out;
    }

    /**
     * `POST /api/v3/trade/place-strategy-order` body (tpsl · full).
     *  · 롱 포지션 청산 = sell, 숏 포지션 청산 = buy
     *  · 헤지 모드   : posSide=long/short
     *  · 단방향 모드 : reduceOnly=yes (posSide 를 보내지 않는다)
     */
    public static Map<String, String> placeBody(
            String symbol, String holdSide, boolean hedge, String marginMode, String trigger, String clientOid) {
        Map<String, String> body = new LinkedHashMap<>();
        boolean longSide = !"short".equalsIgnoreCase(trim(holdSide));
        body.put("category", CATEGORY);
        body.put("symbol", trim(symbol));
        body.put("type", TYPE_TPSL);
        body.put("side", longSide ? "sell" : "buy");
        if (hedge) body.put("posSide", longSide ? "long" : "short");
        else body.put("reduceOnly", "yes");
        body.put("marginMode", "isolated".equalsIgnoreCase(trim(marginMode)) ? "isolated" : "crossed");
        body.put("tpslMode", TPSL_MODE_FULL);
        body.put("stopLoss", trim(trigger));
        body.put("slTriggerBy", TRIGGER_BY_MARK);
        body.put("slOrderType", ORDER_TYPE_MARKET);
        String oid = trim(clientOid);
        if (!oid.isEmpty()) body.put("clientOid", oid);
        return body;
    }

    /** `modify-strategy-order` body — 트리거만 바꾼다(수량·TP 는 건드리지 않는다). */
    public static Map<String, String> modifyBody(String orderId, String trigger) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("orderId", trim(orderId));
        body.put("stopLoss", trim(trigger));
        body.put("slTriggerBy", TRIGGER_BY_MARK);
        body.put("slOrderType", ORDER_TYPE_MARKET);
        return body;
    }

    /** `cancel-strategy-order` body — orderId 하나면 된다. */
    public static Map<String, String> cancelBody(String orderId) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("orderId", trim(orderId));
        return body;
    }

    /**
     * 본절 SL 등록의 멱등 키 — 같은 포지션·가격이면 같은 값이 나온다.
     *  · 응답이 유실돼 다음 주기에 다시 등록해도 거래소가 중복(25212)으로 걸러 준다.
     *  · 가격이 바뀌면 새 키가 되어 정상적으로 다시 걸린다.
     */
    public static String clientOid(String symbol, String holdSide, String trigger) {
        String seed = trim(symbol).toUpperCase(Locale.ROOT) + "|"
                + trim(holdSide).toLowerCase(Locale.ROOT) + "|" + trim(trigger);
        return "be" + Integer.toHexString(seed.hashCode());
    }

    /* ------------------------------------------------------------------ */

    private static Map<String, String> row(
            String planType, String trigger, String orderId, String posSide,
            String qty, String marginMode, String tpslMode) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("planType", planType);
        row.put("triggerPrice", trigger);
        row.put("orderId", orderId);
        row.put("posSide", trim(posSide));
        String size = trim(qty);
        if (!size.isEmpty()) row.put("size", size);
        String margin = trim(marginMode);
        if (!margin.isEmpty()) row.put("marginMode", margin);
        String mode = trim(tpslMode);
        if (!mode.isEmpty()) row.put("tpslMode", mode);
        return row;
    }

    /** 가격 문자열 — 값이 0 이하거나 읽을 수 없으면 빈 문자열(계획 주문을 만들지 않는다). */
    static String price(String raw) {
        String value = trim(raw);
        if (value.isEmpty()) return "";
        try {
            return Double.parseDouble(value) > 0 ? value : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
