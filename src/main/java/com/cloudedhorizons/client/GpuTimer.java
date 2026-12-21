package com.cloudedhorizons.client;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;

import com.cloudedhorizons.CloudedHorizons;

/**
 * Measures the GPU time of a section of the frame with {@code GL_TIME_ELAPSED} queries while {@link #enabled} is on
 * ({@code /clouds profile}), and logs the average and maximum every {@link #LOG_INTERVAL_MS}. The results are read
 * from a ring of queries a few frames later, once they are available, so measuring never stalls the CPU. Sections
 * must not nest (one time query at a time). While measuring, each section ends with a full memory barrier: without
 * it, a small compute dispatch can still be running when the query ends, and its time shows up in the next section.
 */
final class GpuTimer {

    private static final int QUERIES = 8;
    private static final long LOG_INTERVAL_MS = 2000L;

    /** Whether new sections are measured; queries already running are still collected. */
    static boolean enabled;

    private final String name;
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
    private long lastLogMs = System.currentTimeMillis();

    GpuTimer(String name) {
        this.name = name;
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
        long now = System.currentTimeMillis();
        if (now - lastLogMs < LOG_INTERVAL_MS) {
            return;
        }
        if (samples > 0) {
            CloudedHorizons.LOG.info(
                    "GPU time " + name
                            + ": avg "
                            + String.format("%.3f", totalNanos / 1e6 / samples)
                            + " ms, max "
                            + String.format("%.3f", maxNanos / 1e6)
                            + " ms over "
                            + samples
                            + " frames");
        }
        totalNanos = 0L;
        maxNanos = 0L;
        samples = 0;
        lastLogMs = now;
    }
}
