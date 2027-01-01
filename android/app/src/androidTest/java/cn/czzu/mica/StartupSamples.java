package cn.czzu.mica;

import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Test APK only. Samples code locations, never locals, arguments or user data. */
final class StartupSamples {
    private final Thread target;
    private final List<Map<String,Object>> samples = new ArrayList<>();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean done;
    private volatile Throwable failure;
    private long started;
    StartupSamples(Thread target) { this.target = target; }
    void start(long started) {
        this.started = started;
        new Thread(() -> {
            try {
                while (!done && samples.size() < 2000) {
                    long at = SystemClock.elapsedRealtimeNanos();
                    StackTraceElement[] stack = target.getStackTrace();
                    long captured = SystemClock.elapsedRealtimeNanos();
                    List<String> frames = new ArrayList<>();
                    for (StackTraceElement frame : stack)
                        frames.add(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                    samples.add(Map.of("atMs", (at - started) / 1000000.0, "captureMs", (captured - at) / 1000000.0, "frames", frames));
                    SystemClock.sleep(20);
                }
            } catch (Throwable error) { failure = error; }
            finally { stopped.countDown(); }
        }, "mica-startup-sampler").start();
    }
    void stop() { done = true; }
    Map<String,Object> result() {
        try {
            if (!stopped.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Owned startup sampler did not stop");
        } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
        if (failure != null) throw new IllegalStateException("Owned startup sampler failed", failure);
        if (samples.size() >= 2000) throw new IllegalStateException("Owned startup sampler reached its bound");
        return Map.of("intervalMs", 20, "samples", samples,
            "boundary", "Actual onCreate stack samples, not exact phase timings; sampling can perturb the main thread. Unprofiled launches are measured separately. Code locations only.");
    }
}
