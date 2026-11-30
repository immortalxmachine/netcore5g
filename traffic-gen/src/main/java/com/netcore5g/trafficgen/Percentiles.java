package com.netcore5g.trafficgen;

import java.util.Arrays;

/**
 * Latency percentiles from raw RTT samples.
 *
 * SORT vs HISTOGRAM: we store every sample in a preallocated long[] and sort it ONCE at the end
 * (O(n log n), ~1 s for tens of millions of longs). That gives EXACT percentiles with trivial
 * code. A histogram (e.g. HdrHistogram) uses constant memory and is what you'd use for a
 * long-running service or billions of samples, but it trades exactness for bucket resolution and
 * adds a dependency. For a 10-60 s load test (at most a few million samples = tens of MB) exact
 * sort-once is the simpler, more explainable choice. Preallocating avoids growing an ArrayList of
 * boxed Longs (16+ bytes each plus GC churn) on the hot receive path.
 */
public final class Percentiles {

    private Percentiles() {
    }

    /**
     * Nearest-rank percentile: the smallest sample such that at least p% of samples are <= it.
     * rank = ceil(p/100 * n), answer = sorted[rank - 1].
     *
     * @param sorted samples sorted ascending; only the first {@code count} are used
     * @param p      percentile in (0, 100]
     * @return the sample value, or -1 if there are no samples
     */
    public static long nearestRank(long[] sorted, int count, double p) {
        if (p <= 0 || p > 100) throw new IllegalArgumentException("p must be in (0, 100]");
        if (count <= 0) return -1;
        int rank = (int) Math.ceil(p / 100.0 * count);
        int idx = Math.min(Math.max(rank, 1), count) - 1;
        return sorted[idx];
    }

    /** Sort the first {@code count} samples in place (call once, then ask for several percentiles). */
    public static void sort(long[] samples, int count) {
        Arrays.sort(samples, 0, count);
    }
}
