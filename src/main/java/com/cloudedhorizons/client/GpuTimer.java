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
        logAll();
    }

    /** Counts an unpaused client tick, for the per-tick total. */
    static void tick() {
        if (enabled) {
            ticks++;
        }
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
            pending = (pending + 1) % QUERIES;
            running--;
        }
    }
}
