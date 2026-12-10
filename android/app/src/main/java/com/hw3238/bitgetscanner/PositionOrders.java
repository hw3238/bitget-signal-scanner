package com.hw3238.bitgetscanner;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 📊 포지션 관제탑 주문 계산 — 반익절 수량 · 대기 TP/SL 트리거 병합 (v1.7.0).
 *
 *  OKX 판(v1.1.2)에서 검증한 규칙을 비트겟 계약 단위에 맞춰 그대로 옮겼다.
 *  Android·JSON 의존성이 없어 `javac` 단위 검증(`scripts/native/PositionOrdersTest.java`)이 가능하다.
 *
 *  ① 반익절 — 보유 수량 × percent(%) 를 거래소 수량 단위(max(10^-volumePlace, sizeMultiplier))로 **내림**.
 *     · 내림 결과가 최소 수량보다 작으면 주문하지 않는다(거래소 거절로 포지션 전체가 흔들리지 않게).
 *  ② 대기 TP/SL 병합 — 포지션 응답의 presetStopLossPrice/presetStopSurplusPrice 가 0 이어도
 *     `orders-plan-pending` 의 계획 주문 트리거를 채워 '미설정'으로 잘못 보이지 않게 한다.
 *     · 거래소가 이미 준 값이 있으면 그 값이 우선(같은 방향 계획 주문만 본다).
 */
final class PositionOrders {

    private PositionOrders() {}

    /** 반익절 계산 결과 */
    static final class Split {
        /** 거래소 단위로 내린 주문 수량 문자열 */
        final String size;
        final double closed;
        final double remaining;
        final double percent;
        final boolean ok;
        final String reason;

        Split(String size, double closed, double remaining, double percent, boolean ok, String reason) {
            this.size = size == null ? "" : size;
            this.closed = closed;
            this.remaining = remaining;
            this.percent = percent;
            this.ok = ok;
            this.reason = reason == null ? "" : reason;
        }
    }

    /** 거래소 수량 단위로 내림 — QtyStep 과 같은 규칙(순수 계산) */
    static String floorToStep(double qty, int volumePlace, double sizeMultiplier) {
        if (!(qty > 0) || Double.isNaN(qty) || Double.isInfinite(qty)) return "";
        int vp = Math.max(0, Math.min(8, volumePlace));
        BigDecimal step = BigDecimal.ONE.movePointLeft(vp);
        if (sizeMultiplier > 0) {
            BigDecimal mult = BigDecimal.valueOf(sizeMultiplier);
            if (mult.compareTo(step) > 0) step = mult;
        }
        BigDecimal steps = BigDecimal.valueOf(qty).divide(step, 0, RoundingMode.DOWN);
        BigDecimal value = steps.multiply(step).setScale(Math.max(0, Math.min(8, vp)), RoundingMode.DOWN);
        if (value.compareTo(BigDecimal.ZERO) <= 0) return "";
        return value.stripTrailingZeros().toPlainString();
    }

    /**
     * 반익절 분할 계산.
     * @param total   현재 보유 수량(코인)
     * @param percent 익절 비중(%) — 1~99 로 제한
     * @param minTradeNum 거래소 최소 주문 수량(코인) — 모르면 0
     */
    static Split partialSplit(double total, double percent, int volumePlace, double sizeMultiplier, double minTradeNum) {
        if (!(total > 0) || Double.isNaN(total) || Double.isInfinite(total)) {
            return new Split("", 0, 0, percent, false, "청산할 포지션이 없습니다.");
        }
        double pct = Math.max(1, Math.min(99, Double.isNaN(percent) ? 50 : percent));
        double want = total * pct / 100.0;
        String size = floorToStep(want, volumePlace, sizeMultiplier);
        double closedQty = num(size);
        if (!(closedQty > 0)) {
            return new Split("", 0, total, pct, false,
                    String.format(java.util.Locale.US, "반익절 수량이 거래소 최소 단위(1e-%d)보다 작습니다.", Math.max(0, Math.min(8, volumePlace))));
        }
        if (minTradeNum > 0 && closedQty < minTradeNum) {
            return new Split("", 0, total, pct, false,
                    String.format(java.util.Locale.US, "반익절 수량 %.8f 이 최소 주문 수량 %.8f 보다 작습니다.", closedQty, minTradeNum));
        }
        // 남은 수량도 최소 수량을 못 채우면 분할하지 않는다(반쪽만 남아 관리가 어려워진다).
        double remaining = total - closedQty;
        if (minTradeNum > 0 && remaining > 1e-12 && remaining < minTradeNum) {
            return new Split("", 0, total, pct, false,
                    String.format(java.util.Locale.US, "남는 수량 %.8f 이 최소 주문 수량보다 작아 분할하지 않습니다.", remaining));
        }
        return new Split(size, closedQty, Math.max(0, remaining), pct, true, "");
    }

    /** 계획 주문(TP/SL) — BitgetApi 가 org.json 을 이 모양으로 바꿔 넘긴다 */
    static final class Plan {
        final String planType;
        final String posSide;
        final double trigger;
        final String orderId;

        Plan(String planType, String posSide, double trigger, String orderId) {
            this.planType = planType == null ? "" : planType.trim().toLowerCase(java.util.Locale.ROOT);
            this.posSide = posSide == null ? "" : posSide.trim().toLowerCase(java.util.Locale.ROOT);
            this.trigger = trigger;
            this.orderId = orderId == null ? "" : orderId;
        }
    }

    /** 병합 결과 */
    static final class Tpsl {
        final double stopLoss;
        final double takeProfit;
        final String stopLossId;
        final String takeProfitId;

        Tpsl(double stopLoss, double takeProfit, String stopLossId, String takeProfitId) {
            this.stopLoss = stopLoss;
            this.takeProfit = takeProfit;
            this.stopLossId = stopLossId == null ? "" : stopLossId;
            this.takeProfitId = takeProfitId == null ? "" : takeProfitId;
        }
    }

    static boolean isStopLoss(String planType) {
        return "pos_loss".equals(planType) || "loss_plan".equals(planType);
    }

    static boolean isTakeProfit(String planType) {
        return "pos_profit".equals(planType) || "profit_plan".equals(planType);
    }

    /** 계획 주문이 이 포지션의 것인가 — 헤지: long/short · 단방향: buy/sell·net·빈 값 */
    static boolean sameSide(String planPosSide, String holdSide) {
        String hs = holdSide == null ? "" : holdSide.trim().toLowerCase(java.util.Locale.ROOT);
        String ps = planPosSide == null ? "" : planPosSide.trim().toLowerCase(java.util.Locale.ROOT);
        if (ps.isEmpty() || "net".equals(ps)) return true;
        if (ps.equals(hs)) return true;
        if ("long".equals(hs) && "buy".equals(ps)) return true;
        return "short".equals(hs) && "sell".equals(ps);
    }

    /**
     * 대기 TP/SL 병합 — 포지션 preset 값이 0 인 칸만 계획 주문 트리거로 채운다.
     * @param presetSl 포지션 응답의 presetStopLossPrice
     * @param presetTp 포지션 응답의 presetStopSurplusPrice
     */
    static Tpsl mergePending(double presetSl, double presetTp, List<Plan> plans, String holdSide) {
        double sl = presetSl > 0 ? presetSl : 0;
        double tp = presetTp > 0 ? presetTp : 0;
        String slId = "";
        String tpId = "";
        if (plans == null) return new Tpsl(sl, tp, slId, tpId);
        for (Plan plan : plans) {
            if (plan == null || !(plan.trigger > 0)) continue;
            if (!sameSide(plan.posSide, holdSide)) continue;
            if (isStopLoss(plan.planType) && !(sl > 0)) {
                sl = plan.trigger;
                slId = plan.orderId;
            } else if (isTakeProfit(plan.planType) && !(tp > 0)) {
                tp = plan.trigger;
                tpId = plan.orderId;
            }
        }
        return new Tpsl(sl, tp, slId, tpId);
    }

    static double num(String value) {
        if (value == null) return 0;
        try {
            return Double.parseDouble(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
