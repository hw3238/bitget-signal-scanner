package com.hw3238.bitgetscanner;

import java.util.Locale;

/**
 * 🛡 SL 도달 전 선제 청산 + 수익 중 모멘텀 익절·트레일링 — v1.6.2.
 *
 *  웹의 `src/lib/earlyStop.ts` 와 **같은 규칙**을 쓴다. 실제 청산은 이 판단을 통과한 경우에만
 *  `AutoTradeService` 가 시장가로 넣는다.
 *
 *  청산하는 경우:
 *   1) 반대 시그널 — 포지션을 연 뒤 같은 종목에 반대 방향 시그널이 새로 포착됨
 *      · v1.6.2 — 손실 구간은 물론 **수익 구간(+0.3R 이상)에서도** 수익을 확정하고 정리
 *   2) 구조 붕괴 — 마지막 **마감된** 캔들이 반대쪽 장대봉으로 EMA9·진입가를 함께 이탈
 *   3) 본절 보호 — +0.8R 이상 갔던 포지션이 본절 부근으로 되돌아옴
 *      · v1.5.6 — 50% 반익절을 마친 포지션은 기준을 **+0.05R 이하**로 강화해 남은 절반의 수익이
 *        손실로 뒤집히기 전에 본절 청산한다.
 *   4) 모멘텀 꺾임 익절(v1.6.2) — +0.35R 이상 수익 중, 마감 캔들이 강한 반전봉으로 EMA9을 이탈하거나
 *      RSI(14) 과열·과매수에서 반대로 돌아서면 수익 확정
 *   5) 수익 트레일링(v1.6.2) — +1.2R 이상 갔던 포지션이 고점 대비 40%(최소 0.5R)를 되돌리고
 *      반대 방향으로 마감하면 남은 수익을 지키고 청산
 *
 *  휩쏘 방지: 진입 2분 보호 · 마감 캔들만 사용 · 장대봉(평균 몸통 1.3배·가격 대비 0.15%) 요구 ·
 *  손절가 −0.95R 이내는 거래소 SL 에 맡김 · 같은 종목 5분 쿨다운(서비스 쪽).
 */
final class EarlyStopRule {

    static final long MIN_AGE_MS = 120_000L;
    static final long SIGNAL_MAX_AGE_MS = 6 * 3_600_000L;
    static final long COOLDOWN_MS = 5 * 60_000L;
    /** 구조 붕괴 장대봉 기준 — 직전 10봉 평균 몸통의 배수 */
    static final double BODY_MULT = 1.3;
    static final double MIN_BODY_PCT = 0.0015;
    /** 모멘텀 꺾임 익절 — 강한 반전봉 배수·최소 수익 R */
    static final double MOMENTUM_BODY_MULT = 1.25;
    static final double MOMENTUM_MIN_R = 0.35;
    /** 수익 트레일링 — 최소 고점 R·최소 되돌림 R·되돌림 비율 */
    static final double TRAIL_MIN_PEAK_R = 1.2;
    static final double TRAIL_MIN_GIVEBACK_R = 0.5;
    static final double TRAIL_GIVEBACK_RATIO = 0.4;
    /** RSI(14) 과열/과매도·반전 폭 */
    static final int RSI_PERIOD = 14;
    static final double RSI_HOT = 68;
    static final double RSI_COLD = 32;
    static final double RSI_TURN_DELTA = 2;
    /** EMA9 이탈 판정 여유(0.05%) */
    static final double EMA_BREAK_MARGIN = 0.0005;
    /** 수익 구간 판단에 필요한 최소 마감 봉 수 */
    static final int MIN_CANDLES = 16;

    static final class Decision {
        final boolean exit;
        final String code;
        final String reason;
        final double currentR;

        Decision(boolean exit, String code, String reason, double currentR) {
            this.exit = exit;
            this.code = code;
            this.reason = reason;
            this.currentR = currentR;
        }

        static Decision no(String code, String reason, double currentR) {
            return new Decision(false, code, reason, currentR);
        }
    }

    private EarlyStopRule() {}

    /** 손익 R — 진입가·손절가로 정규화(롱: +가 이익) */
    static double rMultiple(boolean longSide, double entry, double stop, double price) {
        if (!(entry > 0) || !(stop > 0) || !(price > 0)) return 0;
        double risk = Math.abs(entry - stop);
        if (!(risk > 0)) return 0;
        return (longSide ? price - entry : entry - price) / risk;
    }

    static double ema(double[] values, int period) {
        if (values == null || values.length == 0) return 0;
        double k = 2.0 / (period + 1.0);
        double ema = values[0];
        for (int i = 1; i < values.length; i++) ema = values[i] * k + ema * (1 - k);
        return ema;
    }

    /**
     * Wilder RSI 계열 — 값이 모자란 앞 구간은 NaN. 웹 `rsiSeries` 와 같은 계산.
     * (첫 period 개 변화의 단순평균 → 이후 지수평활)
     */
    static double[] rsi(double[] values, int period) {
        int n = values == null ? 0 : values.length;
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = Double.NaN;
        if (n < period + 1) return out;
        double gain = 0;
        double loss = 0;
        for (int i = 1; i <= period; i++) {
            double diff = values[i] - values[i - 1];
            if (diff >= 0) gain += diff;
            else loss -= diff;
        }
        double avgGain = gain / period;
        double avgLoss = loss / period;
        out[period] = rsiValue(avgGain, avgLoss);
        for (int i = period + 1; i < n; i++) {
            double diff = values[i] - values[i - 1];
            double g = diff > 0 ? diff : 0;
            double l = diff < 0 ? -diff : 0;
            avgGain = (avgGain * (period - 1) + g) / period;
            avgLoss = (avgLoss * (period - 1) + l) / period;
            out[i] = rsiValue(avgGain, avgLoss);
        }
        return out;
    }

    private static double rsiValue(double avgGain, double avgLoss) {
        if (avgLoss == 0) return avgGain == 0 ? 50 : 100;
        if (avgGain == 0) return 0;
        return 100 - 100 / (1 + avgGain / avgLoss);
    }

    /**
     * @param candles 오래된 → 최신 순 **마감** 캔들(최소 12개) — 각 {open, high, low, close}
     */
    static Decision decide(
            boolean enabled,
            boolean longSide,
            double entry,
            double stop,
            double price,
            long openedAt,
            long now,
            double peakR,
            long oppositeSignalAt,
            double[][] candles) {
        return decide(enabled, longSide, entry, stop, price, openedAt, now, peakR, oppositeSignalAt, candles, false);
    }

    /**
     * @param partialTpDone 50% 반익절을 이미 마쳤는가 — 본절 보호 기준을 +0.05R 로 강화한다(v1.5.6)
     */
    static Decision decide(
            boolean enabled,
            boolean longSide,
            double entry,
            double stop,
            double price,
            long openedAt,
            long now,
            double peakR,
            long oppositeSignalAt,
            double[][] candles,
            boolean partialTpDone) {
        double r = rMultiple(longSide, entry, stop, price);
        if (!enabled) return Decision.no("off", "조기 손절 보호가 꺼져 있습니다.", r);
        if (!(entry > 0) || !(stop > 0) || !(price > 0)) return Decision.no("none", "진입가·손절가·현재가를 확인하지 못했습니다.", r);
        if (longSide ? price <= stop : price >= stop) return Decision.no("near-stop", "손절가에 이미 닿아 SL 처리에 맡깁니다.", r);
        if (r <= -0.95) return Decision.no("near-stop", "손절가 −0.95R 이내 — SL 처리에 맡깁니다.", r);
        if (now - openedAt < MIN_AGE_MS) return Decision.no("too-early", "진입 직후 2분 보호 구간입니다.", r);

        // 50% 반익절을 마쳤다면 남은 절반의 수익이 손실로 뒤집히기 전에 본절에서 지킨다(v1.5.6).
        if (partialTpDone && r <= 0.05 && r > -0.4) {
            return new Decision(true, "partial-breakeven",
                    String.format(Locale.US, "반익절 후 본절 보호 — 최대 +%.2fR → %.2fR", peakR, r), r);
        }

        int n = candles == null ? 0 : candles.length;

        // 1) 반대 시그널 — v1.6.2 부터 수익 구간도 수익을 확정하고 정리한다.
        if (oppositeSignalAt > openedAt && now - oppositeSignalAt <= SIGNAL_MAX_AGE_MS) {
            String reason = r > 0
                    ? String.format(Locale.US, "수익 중 반대 방향 시그널 — +%.2fR 확정", r)
                    : "반대 방향 시그널 감지";
            return new Decision(true, "opposite-signal", reason, r);
        }

        // 마지막 마감 캔들이 진입 반대 방향으로 마감했는가
        boolean lastAgainst = false;
        if (n >= 1) {
            lastAgainst = longSide ? candles[n - 1][3] < candles[n - 1][0] : candles[n - 1][3] > candles[n - 1][0];
        }

        // 2) 구조 붕괴 — 마감된 캔들 기준
        if (n >= 12) {
            double[] last = candles[n - 1];
            double sum = 0;
            int cnt = 0;
            for (int i = n - 11; i < n - 1; i++) {
                sum += Math.abs(candles[i][3] - candles[i][0]);
                cnt++;
            }
            double avgBody = cnt > 0 ? sum / cnt : 0;
            double body = Math.abs(last[3] - last[0]);
            int from = Math.max(0, n - 30);
            double[] closes = new double[n - from];
            for (int i = from; i < n; i++) closes[i - from] = candles[i][3];
            double ema9 = ema(closes, 9);
            boolean against = longSide ? last[3] < last[0] : last[3] > last[0];
            boolean strong = avgBody > 0 && body >= avgBody * BODY_MULT && body / last[3] >= MIN_BODY_PCT;
            boolean beyondEma = longSide ? last[3] < ema9 * (1 - EMA_BREAK_MARGIN) : last[3] > ema9 * (1 + EMA_BREAK_MARGIN);
            boolean inLoss = longSide ? last[3] < entry : last[3] > entry;
            if (against && strong && beyondEma && inLoss && r <= -0.1) {
                return new Decision(true, "structure-break",
                        "추세 구조 이탈 — " + (longSide ? "음봉" : "양봉") + " 마감이 진입가·EMA9을 함께 이탈", r);
            }
        }

        // 3) 본절 보호
        if (peakR >= 0.8 && r <= 0.05 && r > -0.4) {
            return new Decision(true, "breakeven",
                    String.format(Locale.US, "본절 보호 — 최대 +%.2fR → %.2fR", peakR, r), r);
        }

        // 4) 수익 트레일링 — +1.2R 이상 갔던 포지션이 고점 대비 40%(최소 0.5R)를 반납하고 반대로 마감
        if (peakR >= TRAIL_MIN_PEAK_R && r > 0 && lastAgainst
                && peakR - r >= Math.max(TRAIL_MIN_GIVEBACK_R, peakR * TRAIL_GIVEBACK_RATIO)) {
            return new Decision(true, "profit-trailing",
                    String.format(Locale.US, "수익 트레일링 — 최대 +%.2fR → +%.2fR 되돌림", peakR, r), r);
        }

        // 5) 모멘텀 꺾임 익절 — +0.35R 이상 수익 중 반전봉·RSI 반전
        if (r >= MOMENTUM_MIN_R && n >= 15) {
            double[] last = candles[n - 1];
            double sum = 0;
            int cnt = 0;
            for (int i = n - 11; i < n - 1; i++) {
                sum += Math.abs(candles[i][3] - candles[i][0]);
                cnt++;
            }
            double avgBody = cnt > 0 ? sum / cnt : 0;
            double body = Math.abs(last[3] - last[0]);
            int from = Math.max(0, n - 30);
            double[] closes = new double[n - from];
            for (int i = from; i < n; i++) closes[i - from] = candles[i][3];
            double ema9 = ema(closes, 9);
            boolean strong = avgBody > 0 && body >= avgBody * MOMENTUM_BODY_MULT && body / last[3] >= MIN_BODY_PCT;
            boolean beyondEma = longSide ? last[3] < ema9 * (1 - EMA_BREAK_MARGIN) : last[3] > ema9 * (1 + EMA_BREAK_MARGIN);
            if (lastAgainst && strong && beyondEma) {
                return new Decision(true, "momentum-reversal",
                        "모멘텀 꺾임 — 강한 " + (longSide ? "음봉" : "양봉") + "이 EMA9을 이탈", r);
            }

            if (n >= RSI_PERIOD + 2) {
                double[] closesRsi = new double[n];
                for (int i = 0; i < n; i++) closesRsi[i] = candles[i][3];
                double[] rsi = rsi(closesRsi, RSI_PERIOD);
                double rsiNow = rsi[n - 1];
                double rsiPrev = rsi[n - 2];
                if (!Double.isNaN(rsiNow) && !Double.isNaN(rsiPrev)) {
                    if (longSide && rsiPrev >= RSI_HOT && lastAgainst && rsiNow <= rsiPrev - RSI_TURN_DELTA) {
                        return new Decision(true, "momentum-reversal",
                                String.format(Locale.US, "모멘텀 꺾임 — RSI %.0f 과열 뒤 음봉 마감 · RSI 하락", rsiPrev), r);
                    }
                    if (!longSide && rsiPrev <= RSI_COLD && lastAgainst && rsiNow >= rsiPrev + RSI_TURN_DELTA) {
                        return new Decision(true, "momentum-reversal",
                                String.format(Locale.US, "모멘텀 꺾임 — RSI %.0f 과매도 뒤 양봉 마감 · RSI 상승", rsiPrev), r);
                    }
                }
            }
        }
        return Decision.no("none", "조기 청산 조건에 해당하지 않습니다.", r);
    }
}
