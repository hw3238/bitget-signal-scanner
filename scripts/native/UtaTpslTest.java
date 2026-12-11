package com.hw3238.bitgetscanner;

import java.util.List;
import java.util.Map;

/**
 * UtaTpsl 단위 검증 (v1.7.1) — 통합계정(UTA·v3) TP/SL 전략 주문 어댑터.
 *
 *  · 조회 응답 한 행(SL·TP 동시) → COTA 정규 `pos_loss`/`pos_profit` 두 행 변환
 *  · `place-strategy-order` body — 헤지/단방향·마진 모드·트리거 기준
 *  · `modify-strategy-order`/`cancel-strategy-order` body — 문서 필수값만
 *  · 멱등 clientOid — 같은 포지션·가격이면 같은 값(재시도 중복 방지)
 *
 *   실행: npm run check:native
 */
public final class UtaTpslTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  ✅ " + name + (detail.isEmpty() ? "" : " — " + detail));
        } else {
            fail++;
            System.out.println("  ❌ " + name + (detail.isEmpty() ? "" : " — " + detail));
        }
    }

    public static void main(String[] args) {
        System.out.println("\n🛡 UtaTpsl — 통합계정(v3) TP/SL 전략 주문");

        /* 1) 손절만 있는 행 → pos_loss 한 행 */
        List<Map<String, String>> slOnly =
                UtaTpsl.plans("9001", "long", "0.02", "99500", "", "isolated", "full");
        check("SL 만 있으면 pos_loss 1행", slOnly.size() == 1, String.valueOf(slOnly.size()));
        Map<String, String> loss = slOnly.get(0);
        check("pos_loss 트리거 = stopLoss",
                "pos_loss".equals(loss.get("planType")) && "99500".equals(loss.get("triggerPrice")),
                loss.get("planType") + " @ " + loss.get("triggerPrice"));
        check("orderId·posSide·size 보존",
                "9001".equals(loss.get("orderId")) && "long".equals(loss.get("posSide"))
                        && "0.02".equals(loss.get("size")),
                loss.get("orderId") + " / " + loss.get("posSide") + " / " + loss.get("size"));
        check("마진·TPSL 모드 전달", "isolated".equals(loss.get("marginMode")) && "full".equals(loss.get("tpslMode")),
                loss.get("marginMode") + " / " + loss.get("tpslMode"));

        /* 2) SL·TP 가 같이 온 행 → 두 행으로 분리, 손절이 먼저 */
        List<Map<String, String>> both =
                UtaTpsl.plans("9002", "short", "1", "110000", "90000", "", "");
        check("SL·TP 동시 → 2행", both.size() == 2, String.valueOf(both.size()));
        check("손절 행이 먼저",
                both.size() == 2 && "pos_loss".equals(both.get(0).get("planType"))
                        && "110000".equals(both.get(0).get("triggerPrice")),
                both.isEmpty() ? "" : both.get(0).get("planType"));
        check("익절 행 트리거 = takeProfit",
                both.size() == 2 && "pos_profit".equals(both.get(1).get("planType"))
                        && "90000".equals(both.get(1).get("triggerPrice")),
                both.size() < 2 ? "" : both.get(1).get("triggerPrice"));
        check("응답에 없는 마진·모드 키는 넣지 않는다",
                both.size() == 2 && !both.get(0).containsKey("marginMode") && !both.get(0).containsKey("tpslMode"), "");

        /* 3) 트리거가 0·빈 값·숫자가 아니면 행을 만들지 않는다 */
        check("SL/TP 0 이면 빈 목록", UtaTpsl.plans("9003", "long", "1", "0", "0", "", "").isEmpty(), "");
        check("빈 값·공백도 빈 목록",
                UtaTpsl.plans("9003", "long", "", "  ", "", "", "").isEmpty(), "");
        check("숫자가 아닌 값은 무시",
                UtaTpsl.plans("9003", "long", "1", "abc", "101000", "", "").size() == 1, "");

        /* 4) 단방향(net) — posSide 가 비어도 그대로 넘긴다(판단은 BreakevenRule/PositionOrders) */
        List<Map<String, String>> oneWay = UtaTpsl.plans("9004", "", "1", "2450", "", "", "");
        check("posSide 빈 값 보존", oneWay.size() == 1 && "".equals(oneWay.get(0).get("posSide")), "");

        /* 5) place body — 헤지 롱 청산 = sell + posSide long */
        Map<String, String> hedgeLong = UtaTpsl.placeBody("BTCUSDT", "long", true, "crossed", "100000", "be1234");
        check("헤지 롱: sell + posSide long",
                "sell".equals(hedgeLong.get("side")) && "long".equals(hedgeLong.get("posSide")),
                hedgeLong.get("side") + " / " + hedgeLong.get("posSide"));
        check("헤지에서는 reduceOnly 를 보내지 않는다", !hedgeLong.containsKey("reduceOnly"), "");
        check("공통 필드: category·symbol·type",
                "USDT-FUTURES".equals(hedgeLong.get("category"))
                        && "BTCUSDT".equals(hedgeLong.get("symbol"))
                        && "tpsl".equals(hedgeLong.get("type")),
                hedgeLong.get("category") + " · " + hedgeLong.get("symbol") + " · " + hedgeLong.get("type"));
        check("포지션 전체 손절(full) · mark 기준 · 시장가",
                "full".equals(hedgeLong.get("tpslMode"))
                        && "mark".equals(hedgeLong.get("slTriggerBy"))
                        && "market".equals(hedgeLong.get("slOrderType")),
                hedgeLong.get("tpslMode") + " / " + hedgeLong.get("slTriggerBy"));
        check("손절가·clientOid 전달",
                "100000".equals(hedgeLong.get("stopLoss")) && "be1234".equals(hedgeLong.get("clientOid")),
                hedgeLong.get("stopLoss") + " / " + hedgeLong.get("clientOid"));

        /* 6) place body — 헤지 숏 청산 = buy + posSide short */
        Map<String, String> hedgeShort = UtaTpsl.placeBody("ETHUSDT", "short", true, "isolated", "2500", "");
        check("헤지 숏: buy + posSide short",
                "buy".equals(hedgeShort.get("side")) && "short".equals(hedgeShort.get("posSide")),
                hedgeShort.get("side") + " / " + hedgeShort.get("posSide"));
        check("격리 모드 전달", "isolated".equals(hedgeShort.get("marginMode")), hedgeShort.get("marginMode"));
        check("clientOid 가 비면 키를 넣지 않는다", !hedgeShort.containsKey("clientOid"), "");

        /* 7) place body — 단방향은 reduceOnly=yes, posSide 없음 */
        Map<String, String> oneWayLong = UtaTpsl.placeBody("BTCUSDT", "long", false, "", "100000", "");
        check("단방향 롱: sell + reduceOnly yes",
                "sell".equals(oneWayLong.get("side")) && "yes".equals(oneWayLong.get("reduceOnly")),
                oneWayLong.get("side") + " / " + oneWayLong.get("reduceOnly"));
        check("단방향에서는 posSide 를 보내지 않는다", !oneWayLong.containsKey("posSide"), "");
        check("마진 모드 기본값 crossed", "crossed".equals(oneWayLong.get("marginMode")), oneWayLong.get("marginMode"));
        Map<String, String> oneWayShort = UtaTpsl.placeBody("BTCUSDT", "short", false, "weird", "100000", "");
        check("단방향 숏: buy + reduceOnly yes",
                "buy".equals(oneWayShort.get("side")) && "yes".equals(oneWayShort.get("reduceOnly")),
                oneWayShort.get("side"));

        /* 8) modify body — 문서 필수값만(orderId + 손절 트리거) */
        Map<String, String> modify = UtaTpsl.modifyBody("9100", "100000");
        check("modify: orderId·stopLoss·기준·주문형식",
                "9100".equals(modify.get("orderId"))
                        && "100000".equals(modify.get("stopLoss"))
                        && "mark".equals(modify.get("slTriggerBy"))
                        && "market".equals(modify.get("slOrderType")),
                modify.toString());
        check("modify: category·symbol 을 넣지 않는다",
                !modify.containsKey("category") && !modify.containsKey("symbol"), "");

        /* 9) cancel body — orderId 하나 */
        Map<String, String> cancel = UtaTpsl.cancelBody("9101");
        check("cancel: orderId 하나", cancel.size() == 1 && "9101".equals(cancel.get("orderId")), cancel.toString());

        /* 10) 멱등 clientOid — 같은 입력 같은 값 · v3 형식(32자·허용 문자) */
        String oid1 = UtaTpsl.clientOid("BTCUSDT", "long", "100000");
        String oid2 = UtaTpsl.clientOid("btcusdt", "LONG", "100000");
        String oid3 = UtaTpsl.clientOid("BTCUSDT", "long", "100100");
        check("같은 포지션·가격 → 같은 clientOid", oid1.equals(oid2), oid1);
        check("가격이 바뀌면 새 clientOid", !oid1.equals(oid3), oid1 + " vs " + oid3);
        check("clientOid 형식(≤32자·허용 문자)", oid1.length() <= 32 && oid1.matches("^[.A-Za-z0-9:_/-]+$"), oid1);

        System.out.println();
        System.out.println("UtaTpsl 검증: " + pass + "/" + (pass + fail) + " 통과");
        if (fail > 0) System.exit(1);
    }
}
