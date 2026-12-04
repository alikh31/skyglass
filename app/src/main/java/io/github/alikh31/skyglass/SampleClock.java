package io.github.alikh31.skyglass;

/**
 * Maps the glasses' IMU timestamps to System.nanoTime. Network arrival adds 0..several ms of delay, never
 * less than the true minimum, so the offset follows the smallest (arrival - device) seen, drifting up slowly
 * so clock drift and reconnects are tracked.
 */
final class SampleClock {
    private long offset;
    private boolean init;

    long toLocal(long deviceNs, long arrivalNs) {
        long o = arrivalNs - deviceNs;
        if (!init || o < offset || o - offset > 200_000_000L) { offset = o; init = true; }
        else offset += (o - offset) / 2000;
        return deviceNs + offset;
    }
}
