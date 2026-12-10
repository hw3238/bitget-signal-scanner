package com.hw3238.bitgetscanner;

import java.util.ArrayList;
import java.util.List;

/**
 * PositionOrders 단위 검증 (v1.7.0) — 반익절 수량 내림/최소수량, 대기 TP·SL 트리거 병합.
 *   실행: npm run check:native
 */
public final class PositionOrdersTest {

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
        System.out.println("\n📊 PositionOrders — 반익절·대기 TP/SL 병합");

        /* 1) 수량 내림 — BTC(volumePlace 4) 0.03 × 50% = 0.015 → 0.0150 */
        PositionOrders.Split btc = PositionOrders.partialSplit(0.03, 50, 4, 0.0001, 0.0001);
        check("BTC 50% 반익절 = 0.015", btc.ok && Math.abs(btc.closed - 0.015) < 1e-9,
                btc.size + " · 남은 " + btc.remaining);

        /* 2) 수량 단위(step 10) — 7장 × 50% = 3.5 → 3 (10 미만은 0 → 거절) */
        PositionOrders.Split step10 = PositionOrders.partialSplit(7, 50, 0, 10, 10);
        check("수량 단위 10 — 3.5 → 0(거절)", !step10.ok, step10.reason.isEmpty() ? "통과" : step10.reason);

        /* 3) 수량 단위 1 — 7 × 50% = 3.5 → 3, 남은 4 */
        PositionOrders.Split step1 = PositionOrders.partialSplit(7, 50, 0, 1, 1);
        check("수량 단위 1 — 7 × 50% → 3 / 남은 4", step1.ok && step1.size.equals("3") && Math.abs(step1.remaining - 4) < 1e-9,
                step1.size + " · 남은 " + step1.remaining);

        /* 4) 남는 수량이 최소 미만이면 분할하지 않는다 — 1.4 × 50% = 0.7 → 0.7, 남은 0.7 < 1 */
        PositionOrders.Split leftover = PositionOrders.partialSplit(1.4, 50, 4, 0, 1.0);
        check("남는 수량이 최소 미만이면 거절", !leftover.ok, leftover.reason);

        /* 5) 포지션 없음 */
        PositionOrders.Split none = PositionOrders.partialSplit(0, 50, 4, 0, 0);
        check("포지션 0 → 거절", !none.ok && none.reason.contains("포지션"), none.reason);

        /* 6) percent 범위 — 200% → 99% 로 제한 */
        PositionOrders.Split clampHigh = PositionOrders.partialSplit(100, 200, 2, 0, 0);
        check("percent 200 → 99% 제한", clampHigh.ok && Math.abs(clampHigh.percent - 99) < 1e-9,
                clampHigh.size + " (" + clampHigh.percent + "%)");

        /* 7) 대기 TP/SL 병합 — preset 이 0 이면 계획 주문 트리거로 채운다 */
        List<PositionOrders.Plan> plans = new ArrayList<>();
        plans.add(new PositionOrders.Plan("pos_loss", "long", 95000, "sl-1"));
        plans.add(new PositionOrders.Plan("pos_profit", "long", 105000, "tp-1"));
        PositionOrders.Tpsl merged = PositionOrders.mergePending(0, 0, plans, "long");
        check("대기 SL 트리거 채움", Math.abs(merged.stopLoss - 95000) < 1e-9 && merged.stopLossId.equals("sl-1"),
                "SL " + merged.stopLoss);
        check("대기 TP 트리거 채움", Math.abs(merged.takeProfit - 105000) < 1e-9 && merged.takeProfitId.equals("tp-1"),
                "TP " + merged.takeProfit);

        /* 8) 포지션 preset 이 있으면 그 값이 우선 */
        PositionOrders.Tpsl preset = PositionOrders.mergePending(94000, 108000, plans, "long");
        check("preset 값 우선", Math.abs(preset.stopLoss - 94000) < 1e-9 && Math.abs(preset.takeProfit - 108000) < 1e-9,
                "SL " + preset.stopLoss + " · TP " + preset.takeProfit);

        /* 9) 반대 방향(숏) 계획 주문은 롱 포지션에 붙지 않는다 */
        List<PositionOrders.Plan> shortPlans = new ArrayList<>();
        shortPlans.add(new PositionOrders.Plan("pos_loss", "short", 50000, "sl-short"));
        PositionOrders.Tpsl sideMix = PositionOrders.mergePending(0, 0, shortPlans, "long");
        check("반대 방향 계획 주문 제외", sideMix.stopLoss == 0, "SL " + sideMix.stopLoss);

        /* 10) 단방향(buy/sell)·net 표기도 같은 포지션으로 본다 */
        List<PositionOrders.Plan> oneWay = new ArrayList<>();
        oneWay.add(new PositionOrders.Plan("pos_loss", "sell", 2450, "sl-sell"));
        PositionOrders.Tpsl oneWayMerged = PositionOrders.mergePending(0, 0, oneWay, "short");
        check("단방향 sell → 숏 포지션 SL", Math.abs(oneWayMerged.stopLoss - 2450) < 1e-9, "SL " + oneWayMerged.stopLoss);

        /* 11) 트리거 0 인 계획 주문은 무시 */
        List<PositionOrders.Plan> zero = new ArrayList<>();
        zero.add(new PositionOrders.Plan("pos_loss", "long", 0, "sl-0"));
        PositionOrders.Tpsl zeroMerged = PositionOrders.mergePending(0, 0, zero, "long");
        check("트리거 0 계획 주문 무시", zeroMerged.stopLoss == 0, "SL " + zeroMerged.stopLoss);

        System.out.println(String.format("\nPositionOrders 검증: %d/%d 통과", pass, pass + fail));
        if (fail > 0) System.exit(1);
    }
}
