package com.ridermesh.lab.transport;

/** Transport-independent congestion controller. One sample per roughly 1s.
 * Negative RTT values mean unknown (-1) or stalled (-2). Never equate RTT
 * with voice latency, or a good result with radio signal strength.
 */
public final class LinkPolicy {
    public static final long MAX_PENDING_MS = 250;
    private static final int[] RATES = {24000, 16000, 12000};
    private int level, poor, steady;
    private String label = "Waiting";
    public int sample(long pendingMs, int rttMs, int drops) {
        boolean degraded = pendingMs >= MAX_PENDING_MS || rttMs == -2 || rttMs >= 350 || drops >= 3;
        boolean good = pendingMs < 100 && rttMs >= 0 && rttMs < 180 && drops == 0;
        if (degraded) {
            poor++; steady = 0; label = "Congested";
            if (poor >= 2) { level = Math.min(2, level + 1); poor = 0; }
        } else if (good) {
            poor = 0; steady++; label = "Recovering";
            if (steady >= 8) { level = Math.max(0, level - 1); steady = 0; }
            if (level == 0) label = "Steady";
        } else {
            poor = 0; steady = 0; label = rttMs < 0 ? "Waiting" : "Variable";
        }
        return RATES[level];
    }
    public String label() { return label; }
}
