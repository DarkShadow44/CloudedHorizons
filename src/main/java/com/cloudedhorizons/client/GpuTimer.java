package com.cloudedhorizons.client;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;

import com.cloudedhorizons.CloudedHorizons;

/**
 * Measures the GPU time of a section of the frame with {@code GL_TIME_ELAPSED} queries while {@link #enabled} is on
 * ({@code /clouds profile}), and logs the average and maximum every {@link #LOG_INTERVAL_MS} ({@link #logAll}). The
 * results are read from a ring of queries a few frames later, once they are available, so measuring never stalls the
 * CPU. Sections must not nest (one time query at a time). While measuring, each section ends with a full memory
 * barrier: without it, a small compute dispatch can still be running when the query ends, and its time shows up in
 * the next section.
 * <p>
 * A section may run several times per frame (once per level) or only on some frames (meshing, while the clouds
 * morph), so its average is per run. The totals add up all runs of the sections that run per frame (drawing) and per
 * tick (the field and meshing), divided by the frames and ticks of the interval.
 * <p>
 * A run ({@link #startRun} to {@link #finishRun}, for {@code /clouds benchmark}) adds up the same over its whole
 * length, apart from the intervals.
 */
final class GpuTimer {

    private static final int QUERIES = 8;
    private static final long LOG_INTERVAL_MS = 2000L;

    /** Whether new sections are measured; queries already running are still collected. */
    static boolean enabled;

    private static final List<GpuTimer> ALL = new ArrayList<>();
    /** Frames and ticks since the last log, counted while {@link #enabled}. */
    private static int frames;
    private static int ticks;
    private static long lastLogMs = System.currentTimeMillis();
    /** Whether a run is being measured, its frames and ticks, and when it started. */
    private static boolean runActive;
    private static int runFrames;
    private static int runTicks;
    private static long runStartMs;
    /** The totals of the last finished run, in milliseconds. */
    private static double runFrameMs;
    private static double runTickMs;

    private final String name;
    /** Whether the section runs per frame (drawing) or per tick (the field and meshing), for the totals. */
    private final boolean perFrame;
    private final int[] queries = new int[QUERIES];
    /** Next query to begin, the oldest query still waiting for its result, and how many are waiting. */
    private int next;
    private int pending;
    private int running;
    /** Whether the current section is measured, so {@link #end()} matches {@link #begin()}. */
    private boolean measuring;
    private long totalNanos;
    private long maxNanos;
    private int samples;
    /** The same over the current run. */
    private long runNanos;
    private long runMaxNanos;
    private int runSamples;

    GpuTimer(String name, boolean perFrame) {
        this.name = name;
        this.perFrame = perFrame;
        ALL.add(this);
    }

    /** Counts a frame of the world's render; call once per frame. Logs all sections every {@link #LOG_INTERVAL_MS}. */
    static void frame() {
        if (enabled) {
            frames++;
        }
        if (runActive) {
            runFrames++;
        }
        logAll();
    }

    /** Counts an unpaused client tick, for the per-tick total. */
    static void tick() {
        if (enabled) {
            ticks++;
        }
        if (runActive) {
            runTicks++;
        }
    }

    /** Starts a run: from now on, every section's results and the frames and ticks also add up for the run. */
    static void startRun() {
        for (GpuTimer timer : ALL) {
            timer.collect();
            timer.runNanos = 0L;
            timer.runMaxNanos = 0L;
            timer.runSamples = 0;
        }
        runFrames = 0;
        runTicks = 0;
        runStartMs = System.currentTimeMillis();
        runActive = true;
    }

    /**
     * Ends the run and returns its results, one line per section, then the totals as the last line. Collects what is
     * available first: call it once the measured queries are done (after glFinish).
     */
    static List<String> finishRun() {
        double seconds = (System.currentTimeMillis() - runStartMs) / 1000.0D;
        long frameNanos = 0L;
        long tickNanos = 0L;
        List<String> lines = new ArrayList<>();
        for (GpuTimer timer : ALL) {
            timer.collect();
            if (timer.runSamples > 0) {
                lines.add(
                        "GPU time " + timer.name
                                + ": avg "
                                + String.format("%.3f", timer.runNanos / 1e6 / timer.runSamples)
                                + " ms, max "
                                + String.format("%.3f", timer.runMaxNanos / 1e6)
                                + " ms over "
                                + timer.runSamples
                                + " runs");
            }
            if (timer.perFrame) {
                frameNanos += timer.runNanos;
            } else {
                tickNanos += timer.runNanos;
            }
        }
        runActive = false;
        runFrameMs = runFrames > 0 ? frameNanos / 1e6 / runFrames : 0.0D;
        runTickMs = runTicks > 0 ? tickNanos / 1e6 / runTicks : 0.0D;
        lines.add(
                String.format("%.3f", runFrameMs) + " ms per frame ("
                        + runFrames
                        + " frames), "
                        + String.format("%.3f", runTickMs)
                        + " ms per tick ("
                        + runTicks
                        + " ticks), "
                        + String.format("%.1f", (frameNanos + tickNanos) / 1e6 / seconds)
                        + " ms per second over "
                        + String.format("%.1f", seconds)
                        + " s");
        return lines;
    }

    /** The last finished run's drawing time per frame in milliseconds. */
    static double runFrameMs() {
        return runFrameMs;
    }

    /** The last finished run's field and meshing time per tick in milliseconds. */
    static double runTickMs() {
        return runTickMs;
    }

    /**
     * Logs every section's average and maximum per run, then the totals per frame, per tick and per second, and starts
     * a new interval.
     */
    private static void logAll() {
        long now = System.currentTimeMillis();
        if (now - lastLogMs < LOG_INTERVAL_MS) {
            return;
        }
        long frameNanos = 0L;
        long tickNanos = 0L;
        for (GpuTimer timer : ALL) {
            timer.collect();
            if (timer.samples > 0) {
                CloudedHorizons.LOG.info(
                        "GPU time " + timer.name
                                + ": avg "
                                + String.format("%.3f", timer.totalNanos / 1e6 / timer.samples)
                                + " ms, max "
                                + String.format("%.3f", timer.maxNanos / 1e6)
                                + " ms over "
                                + timer.samples
                                + " runs");
            }
            if (timer.perFrame) {
                frameNanos += timer.totalNanos;
            } else {
                tickNanos += timer.totalNanos;
            }
            timer.totalNanos = 0L;
            timer.maxNanos = 0L;
            timer.samples = 0;
        }
        if (frames > 0 || ticks > 0) {
            double seconds = (now - lastLogMs) / 1000.0D;
            CloudedHorizons.LOG.info(
                    "GPU time total: " + String.format("%.3f", frames > 0 ? frameNanos / 1e6 / frames : 0.0D)
                            + " ms per frame (drawing, "
                            + frames
                            + " frames), "
                            + String.format("%.3f", ticks > 0 ? tickNanos / 1e6 / ticks : 0.0D)
                            + " ms per tick (field and meshing, "
                            + ticks
                            + " ticks), "
                            + String.format("%.1f", (frameNanos + tickNanos) / 1e6 / seconds)
                            + " ms per second");
        }
        frames = 0;
        ticks = 0;
        lastLogMs = now;
    }

    void begin() {
        if (running > 0) {
            collect();
        }
        // All queries still waiting: skip this frame rather than reuse one.
        measuring = enabled && running < QUERIES;
        if (!measuring) {
            return;
        }
        if (queries[0] == 0) {
            for (int i = 0; i < QUERIES; i++) {
                queries[i] = GL15.glGenQueries();
            }
        }
        GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, queries[next]);
    }

    void end() {
        if (!measuring) {
            return;
        }
        GL42.glMemoryBarrier(GL42.GL_ALL_BARRIER_BITS);
        GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
        next = (next + 1) % QUERIES;
        running++;
    }

    private void collect() {
        while (running > 0 && GL15.glGetQueryObjecti(queries[pending], GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            long nanos = GL33.glGetQueryObjectui64(queries[pending], GL15.GL_QUERY_RESULT);
            totalNanos += nanos;
            maxNanos = Math.max(maxNanos, nanos);
            samples++;
            if (runActive) {
                runNanos += nanos;
                runMaxNanos = Math.max(runMaxNanos, nanos);
                runSamples++;
            }
            pending = (pending + 1) % QUERIES;
            running--;
        }
    }
}
