package io.github.alikh31.skyglass;

import java.util.Random;

public class ClockTest {
    public static void main(String[] a) {
        int fails = 0;
        Random rnd = new Random(1);
        // Samples: produced every 1 ms, delivered in bursts (0..8 ms extra delay, min 0.3 ms).
        SampleClock sc = new SampleClock();
        double err = 0, arrErr = 0; int m = 0;
        long devBase = 5_000_000_000L, localBase = 77_000_000_000L;
        for (int i = 0; i < 20000; i++) {
            long dev = devBase + i * 1_000_000L, truthLocal = localBase + i * 1_000_000L;
            long delay = 300_000L + (rnd.nextDouble() < 0.2 ? (long) (rnd.nextDouble() * 8e6) : (long) (rnd.nextDouble() * 5e5));
            long arrival = truthLocal + delay, est = sc.toLocal(dev, arrival);
            if (i > 1000) { err += Math.abs(est - truthLocal); arrErr += Math.abs(arrival - truthLocal); m++; }
        }
        System.out.printf("sample time error: arrival-time %.3f ms, mapped device time %.3f ms%n", arrErr / m / 1e6, err / m / 1e6);
        if (!(err / m < 0.4e6 && err / m < arrErr / m / 2)) { System.out.println("FAIL sample clock"); fails++; } else System.out.println("PASS sample clock");
        System.exit(fails);
    }
}
