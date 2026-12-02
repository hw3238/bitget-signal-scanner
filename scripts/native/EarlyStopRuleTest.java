package com.hw3238.bitgetscanner;

/**
 * 네이티브 조기 청산 규칙 단위 검증 — v1.6.2.
 *
 *  웹 `src/lib/earlyStop.ts` 와 같은 규칙인지 확인한다.
 *   1) 수익 중 반대 시그널 — 수익 확정 청산(사유에 "수익 중")
 *   2) 모멘텀 꺾임 익절 — 강한 반전봉 + EMA9 이탈 / RSI(14) 과열·과매수 반전
 *   3) 수익 트레일링 — +1.2R 이상 뒤 고점 40%(최소 0.5R) 반납 + 반대 마감
 *   4) 기존 규칙(구조 붕괴·본절 보호)은 그대로
 *
 *  실행: npm run check:native
 */
public final class EarlyStopRuleTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("✅ " + name + (detail.isEmpty() ? "" : " — " + detail));
        } else {
            fail++;
            System.out.println("❌ " + name + (detail.isEmpty() ? "" : " — " + detail));
        }
    }

    /** 같은 모양의 봉 n개 — 몸통 |close-open| */
    private static double[][] flat(int count, double open, double close) {
        double[][] out = new double[count][4];
        for (int i = 0; i < count; i++) {
            out[i][0] = open;
            out[i][1] = Math.max(open, close) + 0.05;
            out[i][2] = Math.min(open, close) - 0.05;
            out[i][3] = close;
        }
        return out;
    }

    /** 마지막에 봉 하나를 덧붙인다 */
    private static double[][] append(double[][] bars, double open, double close) {
        double[][] out = new double[bars.length + 1][4];
        for (int i = 0; i < bars.length; i++) out[i] = bars[i];
        out[bars.length] = new double[] {open, Math.max(open, close) + 0.05, Math.min(open, close) - 0.05, close};
        return out;
    }

    /** closes → 봉(시가 = 직전 종가) — 마지막 봉의 방향·몸통이 실제 변화량과 같다 */
    private static double[][] barsFromCloses(double[] closes) {
        double[][] out = new double[closes.length][4];
        for (int i = 0; i < closes.length; i++) {
            double prev = i == 0 ? closes[0] : closes[i - 1];
            double close = closes[i];
            out[i] = new double[] {prev, Math.max(prev, close) + 0.05, Math.min(prev, close) - 0.05, close};
        }
        return out;
    }

    private static double[] patternedCloses(double start, double[] pattern, boolean up) {
        double[] out = new double[pattern.length + 1];
        out[0] = start;
        double p = start;
        for (int i = 0; i < pattern.length; i++) {
            p += up ? pattern[i] : -pattern[i];
            out[i + 1] = p;
        }
        return out;
    }

    private static double[] withLast(double[] closes, double delta) {
        double[] out = new double[closes.length + 1];
        for (int i = 0; i < closes.length; i++) out[i] = closes[i];
        out[closes.length] = closes[closes.length - 1] + delta;
        return out;
    }

    private static boolean contains(String s, String part) {
        return s != null && s.contains(part);
    }

    public static void main(String[] args) {
        long now = 10_000_000L;
        long opened = now - 10 * 60_000L; // 2분 보호 구간 통과
        double[][] none = new double[0][];

        /* 1) 반대 시그널 — v1.6.2 는 수익 구간도 수익 확정 */
        EarlyStopRule.Decision oppProfit = EarlyStopRule.decide(
                true, true, 98, 96, 100.5, opened, now, 0, now - 3 * 60_000L, none, false);
        check("반대 시그널: +1.25R 수익 중에도 청산", oppProfit.exit && "opposite-signal".equals(oppProfit.code),
                oppProfit.code + " " + oppProfit.reason);
        check("반대 시그널: 수익 구간 사유 구분", contains(oppProfit.reason, "수익 중 반대 방향 시그널"), oppProfit.reason);

        EarlyStopRule.Decision oppLoss = EarlyStopRule.decide(
                true, true, 99.5, 97, 98.9, opened, now, 0, now - 3 * 60_000L, none, false);
        check("반대 시그널: 손실 구간은 기존 문구", oppLoss.exit && "반대 방향 시그널 감지".equals(oppLoss.reason), oppLoss.reason);

        /* 2) 모멘텀 꺾임 — 강한 음봉 + EMA9 이탈 (16봉) */
        double[][] momBars = append(flat(15, 100.6, 100.65), 100.8, 100.0);
        EarlyStopRule.Decision mom = EarlyStopRule.decide(
                true, true, 98, 96, 100.5, opened, now, 0, 0, momBars, false);
        check("모멘텀 반전: +1.25R 수익 중 강한 음봉·EMA9 이탈 → 익절", mom.exit && "momentum-reversal".equals(mom.code),
                mom.code + " " + mom.reason);
        check("모멘텀 반전: 사유에 모멘텀 꺾임", contains(mom.reason, "모멘텀 꺾임") && contains(mom.reason, "EMA9"), mom.reason);

        EarlyStopRule.Decision momLowR = EarlyStopRule.decide(
                true, true, 98, 96, 98.4, opened, now, 0, 0, momBars, false);
        check("모멘텀 반전: +0.35R 미만이면 자르지 않는다", !momLowR.exit, momLowR.reason);

        double[][] thinBody = append(flat(15, 100.6, 100.65), 100.65, 100.6);
        EarlyStopRule.Decision momThin = EarlyStopRule.decide(
                true, true, 98, 96, 100.5, opened, now, 0, 0, thinBody, false);
        check("모멘텀 반전: 평범한 몸통의 음봉은 휩쏘로 무시", !momThin.exit, momThin.reason);

        double[][] shortMomentumBars = append(flat(15, 101.4, 101.35), 101.2, 102.0);
        EarlyStopRule.Decision momShort = EarlyStopRule.decide(
                true, false, 104, 106, 101.5, opened, now, 0, 0, shortMomentumBars, false);
        check("모멘텀 반전: 숏도 강한 양봉·EMA9 이탈 → 익절", momShort.exit && "momentum-reversal".equals(momShort.code),
                momShort.code + " " + momShort.reason);

        /* 3) 모멘텀 꺾임 — RSI(14) 과열 반전 */
        double[] pattern = {0.5, 0.45, 0.5, -0.15, 0.5, 0.45, 0.5, -0.2, 0.5, 0.45, 0.5, -0.15, 0.5, 0.45, 0.5, 0.45, 0.5, 0.45, 0.5};
        double[] rising = patternedCloses(98, pattern, true);
        double[] hotCloses = withLast(rising, -0.3);
        double[] hotRsi = EarlyStopRule.rsi(hotCloses, EarlyStopRule.RSI_PERIOD);
        double rsiPrev = hotRsi[hotRsi.length - 2];
        double rsiNow = hotRsi[hotRsi.length - 1];
        check("RSI(14): 상승 뒤 급락 봉 — 과열(68↑) · 2 이상 하락", rsiPrev >= 68 && rsiNow <= rsiPrev - 2,
                String.format(java.util.Locale.US, "%.1f → %.1f", rsiPrev, rsiNow));

        EarlyStopRule.Decision rsiHot = EarlyStopRule.decide(
                true, true, 98, 96, hotCloses[hotCloses.length - 1], opened, now, 0, 0,
                barsFromCloses(hotCloses), false);
        check("모멘텀 반전: RSI 과열 뒤 음봉·RSI 하락 → 익절", rsiHot.exit && "momentum-reversal".equals(rsiHot.code),
                rsiHot.code + " " + rsiHot.reason);
        check("모멘텀 반전: RSI 사유에 과열", contains(rsiHot.reason, "RSI") && contains(rsiHot.reason, "과열"), rsiHot.reason);

        double[] stillUpCloses = withLast(rising, 0.3);
        EarlyStopRule.Decision stillUp = EarlyStopRule.decide(
                true, true, 98, 96, stillUpCloses[stillUpCloses.length - 1], opened, now, 0, 0,
                barsFromCloses(stillUpCloses), false);
        check("모멘텀 반전: RSI 과열이어도 아직 양봉이면 들고 간다", !stillUp.exit, stillUp.reason);

        double[] falling = patternedCloses(106, pattern, false);
        double[] coldCloses = withLast(falling, 0.3);
        double[] coldRsi = EarlyStopRule.rsi(coldCloses, EarlyStopRule.RSI_PERIOD);
        check("RSI(14): 하락 뒤 반등 봉 — 과매수(32↓) · 2 이상 상승",
                coldRsi[coldRsi.length - 2] <= 32 && coldRsi[coldRsi.length - 1] >= coldRsi[coldRsi.length - 2] + 2,
                String.format(java.util.Locale.US, "%.1f → %.1f", coldRsi[coldRsi.length - 2], coldRsi[coldRsi.length - 1]));
        EarlyStopRule.Decision rsiCold = EarlyStopRule.decide(
                true, false, 104, 106, coldCloses[coldCloses.length - 1], opened, now, 0, 0,
                barsFromCloses(coldCloses), false);
        check("모멘텀 반전: 숏은 RSI 과매수 뒤 양봉·RSI 상승 → 익절", rsiCold.exit && "momentum-reversal".equals(rsiCold.code),
                rsiCold.code + " " + rsiCold.reason);
        check("모멘텀 반전: 숏 RSI 사유에 과매수", contains(rsiCold.reason, "과매수"), rsiCold.reason);

        /* 4) 수익 트레일링 */
        double[][] upBars = append(flat(11, 101.85, 101.9), 102.0, 101.75);
        EarlyStopRule.Decision trail = EarlyStopRule.decide(
                true, true, 100, 98, 101.8, opened, now, 2.0, 0, upBars, false);
        check("수익 트레일링: 최대 +2.00R → +0.90R + 반대 마감 → 익절", trail.exit && "profit-trailing".equals(trail.code),
                trail.code + " " + trail.reason);
        check("수익 트레일링: 사유에 최대·현재 R", contains(trail.reason, "최대 +2.00R") && contains(trail.reason, "+0.90R"), trail.reason);

        double[][] withBars = append(flat(11, 101.85, 101.9), 101.75, 102.0);
        EarlyStopRule.Decision trailWith = EarlyStopRule.decide(
                true, true, 100, 98, 101.8, opened, now, 2.0, 0, withBars, false);
        check("수익 트레일링: 같은 방향 마감이면 들고 간다", !trailWith.exit, trailWith.reason);

        EarlyStopRule.Decision trailSmallPeak = EarlyStopRule.decide(
                true, true, 100, 98, 101.8, opened, now, 1.0, 0, upBars, false);
        check("수익 트레일링: 최대 R 이 1.2 미만이면 트레일링 없음", !trailSmallPeak.exit, trailSmallPeak.reason);

        EarlyStopRule.Decision trailShallow = EarlyStopRule.decide(
                true, true, 100, 98, 103, opened, now, 2.0, 0, upBars, false);
        check("수익 트레일링: 되돌림이 고점 40% 미만이면 들고 간다", !trailShallow.exit, trailShallow.reason);

        /* 5) 기존 규칙 유지 — 구조 붕괴·본절 보호 */
        double[][] lossBars = append(flat(11, 100, 100.05), 100, 98.5);
        EarlyStopRule.Decision struct = EarlyStopRule.decide(
                true, true, 99.5, 97, 98.9, opened, now, 0, 0, lossBars, false);
        check("기존: 구조 붕괴 청산 유지", struct.exit && "structure-break".equals(struct.code), struct.reason);
        EarlyStopRule.Decision be = EarlyStopRule.decide(
                true, true, 100, 98, 100.04, opened, now, 1.2, 0, none, false);
        check("기존: 본절 보호 유지", be.exit && "breakeven".equals(be.code), be.reason);

        /* 6) 상수·캔들 최소 수 */
        check("상수: 모멘텀 0.35R · 트레일링 고점 1.2R · 최소 16봉",
                EarlyStopRule.MOMENTUM_MIN_R == 0.35 && EarlyStopRule.TRAIL_MIN_PEAK_R == 1.2 && EarlyStopRule.MIN_CANDLES == 16,
                EarlyStopRule.MOMENTUM_MIN_R + " / " + EarlyStopRule.TRAIL_MIN_PEAK_R + " / " + EarlyStopRule.MIN_CANDLES);
        double[][] fewBars = append(flat(11, 100.6, 100.65), 100.8, 100.0);
        EarlyStopRule.Decision few = EarlyStopRule.decide(
                true, true, 98, 96, 100.5, opened, now, 0, 0, fewBars, false);
        check("봉이 15개 미만이면 모멘텀 판단을 건너뛴다(구조·본절만)", !few.exit, few.reason);

        System.out.println();
        System.out.println("네이티브 조기 청산 단위 검증: " + pass + "/" + (pass + fail) + " 통과");
        if (fail > 0) System.exit(1);
    }
}
