package com.ridermesh.lab.audio;

/** All timestamps are local monotonic nanoseconds. Called under VoiceJitter's lock.
 * Change the receiver delay by at most 20 samples per 960-sample playout slot.
 * The queue continues consuming exactly one Opus packet per normal slot.
 */
final class PlayoutPolicy {
    static final int BASE = 60, LIMIT = 120, FRAME = 960, STEP = 20;
    private static final long MS = 1_000_000L;
    private long previousTime = -1, previousSequence, lastStress = -1, lastRise = -1;
    private int target = BASE, extraSamples, peakTarget = BASE, maxGap, peakWait;
    private double deviation;
    private final int[] waitTimes = new int[251];
    private int observations;
    private final int[] bad = new int[100];
    private int cursor, badCount, count;

    void resetStream() {
        previousTime = lastRise = lastStress = -1;
        deviation = 0;
        target = BASE;
        extraSamples = count = cursor = badCount = 0;
        java.util.Arrays.fill(bad, 0);
    }
    void arrival(long seq, long time) {
        if (previousTime >= 0 && seq <= previousSequence) return;
        if (previousTime >= 0 && time >= previousTime && seq - previousSequence <= 12) {
            long gap = time - previousTime;
            maxGap = Math.max(maxGap, (int)Math.min(60000, gap / MS));
            if (gap <= 240 * MS) {
                double delta = Math.abs(gap / 1e6 - (seq - previousSequence) * 20.0);
                deviation += (delta - deviation) / 16.0;
                if (count >= 25 && (deviation >= 8.0 || delta >= 45.0)) stress(time);
                else if (target > BASE && deviation < 4 && time - lastStress >= 8_000 * MS) {
                    target -= 20;
                    lastStress = time;
                }
            }
        }
        previousTime = time;
        previousSequence = seq;
    }
    void stress(long time) {
        if (count < 25) return;
        lastStress = time;
        if (lastRise < 0 || time - lastRise >= 500 * MS) {
            target = Math.min(LIMIT, target + 20);
            peakTarget = Math.max(peakTarget, target);
            lastRise = time;
        }
    }
    void beginPlayout() { extraSamples = (target - BASE) * 48; }
    int nextSamples() {
        int change = Math.max(-STEP, Math.min(STEP, (target - BASE) * 48 - extraSamples));
        extraSamples += change;
        return FRAME + change;
    }
    int targetMs() { return target; }
    int peakMs() { return peakTarget; }
    int jitterMs() { return (int)Math.round(deviation); }
    int maxGapMs() { return maxGap; }
    void played(long waitNanos) {
        int ms = (int)Math.min(60000, Math.max(0, waitNanos / MS));
        peakWait = Math.max(peakWait, ms);
        waitTimes[Math.min(250, ms)]++;
        observations++;
    }
    int waitP95() {
        if (observations == 0) return -1;
        int rank = (observations * 95 + 99) / 100;
        for (int i=0; i<waitTimes.length; i++) if ((rank -= waitTimes[i]) <= 0) return i;
        return 250;
    }
    int peakWaitMs() { return peakWait; }
    void slot(boolean disrupted) {
        badCount -= bad[cursor];
        bad[cursor] = disrupted ? 1 : 0;
        badCount += bad[cursor];
        cursor = (cursor + 1) % bad.length;
        count = Math.min(count + 1, bad.length);
    }
    String quality(long now) {
        if (previousTime < 0 || now - previousTime > 500 * MS) return "No incoming voice";
        if (count < 25) return "Measuring";
        if (badCount * 100 >= count * 8 || now - previousTime >= 160 * MS) return "Interrupted";
        if (badCount > 0 || deviation >= 8) return "Variable";
        return "Steady";
    }
    // Gentle linear rate adjustment. No new allocations on the audio worker.
    static void resize(short[] src, short[] dst, int length) {
        if (length < FRAME - STEP || length > FRAME + STEP || src.length != FRAME ||
            dst.length < length) throw new IllegalArgumentException("Unexpected PCM frame");
        for (int i=0; i<length-1; i++) {
            int pos = i*(FRAME-1);
            int k = pos/(length-1);
            int fraction = pos%(length-1);
            dst[i] = (short)(src[k] + (src[k+1]-src[k])*fraction/(length-1));
        }
        dst[length-1] = src[FRAME-1];
    }
}
