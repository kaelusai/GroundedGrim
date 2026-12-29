package ac.grim.grimac.checks.impl.movement;

import java.util.Arrays;

/**
 * Rolling median of transaction ping sampled on a fixed cadence.
 * Prevents a single burst of withheld PONG packets from inflating the ping allowance
 * to match the stall duration while preserving tolerance for sustained high latency.
 */
public final class BaselinePingTracker {
    private static final int WINDOW_SIZE = 9;
    private static final long SAMPLE_INTERVAL_MS = 250L;

    private final int[] samples = new int[WINDOW_SIZE];
    private final int[] scratch = new int[WINDOW_SIZE];
    private int count;
    private int cursor;
    private long lastSampleMs;

    public int sample(int txPing, long nowMs) {
        int clamped = Math.max(0, txPing);
        if (count == 0 || nowMs - lastSampleMs >= SAMPLE_INTERVAL_MS) {
            samples[cursor] = clamped;
            cursor = (cursor + 1) % WINDOW_SIZE;
            if (count < WINDOW_SIZE) count++;
            lastSampleMs = nowMs;
        }
        return median();
    }

    public int current(int fallbackPing) {
        return count == 0 ? Math.max(0, fallbackPing) : median();
    }

    public void reset() {
        count = 0;
        cursor = 0;
        lastSampleMs = 0L;
    }

    private int median() {
        System.arraycopy(samples, 0, scratch, 0, count);
        Arrays.sort(scratch, 0, count);
        return scratch[(count - 1) / 2];
    }
}
