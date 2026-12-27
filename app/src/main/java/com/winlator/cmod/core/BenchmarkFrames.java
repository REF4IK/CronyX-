package com.winlator.cmod.core;

import java.util.Arrays;

/** Fixed CLOCK_BOOTTIME window. Empty seconds, including stalls, count towards average FPS. */
public final class BenchmarkFrames {
    private static final long SECOND = 1_000_000_000L;
    private final long start;
    private final int[] buckets;
    private final int[] generated, input;
    private final double[] peaks;
    private long first;
    private long[] intervals;
    private long previous;
    private int count;

    public BenchmarkFrames(long start, int seconds) {
        this.start = start;
        buckets = new int[seconds];
        intervals = new long[Math.min(seconds, 60) * 120];
        generated = new int[seconds]; input = new int[seconds]; peaks = new double[seconds];
    }

    public void accept(long encoded) {
        boolean source = encoded > Long.MAX_VALUE / 2;
        long ns = source ? Long.MAX_VALUE - encoded : Math.abs(encoded);
        if (ns < start || ns - start >= buckets.length * SECOND) return;
        int second = (int)((ns - start) / SECOND);
        if (source) input[second]++;
        else {
            if (encoded < 0 && (count == 0 || ns > previous)) generated[second]++;
            add(ns);
        }
    }

    public int[] input() { return input.clone(); }
    public int[] generated() { return generated.clone(); }
    public double[] peaks() { return peaks.clone(); }
    public long[] intervals() { return Arrays.copyOf(intervals, Math.max(0, count - 1)); }
    public long offset() { return first - start; }
    public BenchmarkFrames snapshot() {
        BenchmarkFrames f = new BenchmarkFrames(start, buckets.length);
        f.intervals = intervals(); f.count = count; f.first = first; f.previous = previous;
        System.arraycopy(buckets,0,f.buckets,0,buckets.length);
        System.arraycopy(input,0,f.input,0,input.length);
        System.arraycopy(generated,0,f.generated,0,generated.length);
        System.arraycopy(peaks,0,f.peaks,0,peaks.length);
        return f;
    }
    public int fpsAt(int second) { return second >= 0 && second < buckets.length ? buckets[second] : 0; }

    public void add(long ns) {
        long delta = ns - start;
        if (delta < 0 || delta >= buckets.length * SECOND || (count > 0 && ns <= previous)) return;
        buckets[(int)(delta / SECOND)]++;
        if (count == 0) first = ns;
        if (count > 0) {
            if (count > intervals.length) intervals = Arrays.copyOf(intervals, intervals.length * 2);
            intervals[count - 1] = ns - previous;
            int index = (int)(delta / SECOND);
            peaks[index] = Math.max(peaks[index], (ns - previous) / 1e6);
        }
        previous = ns;
        count++;
    }

    public int count() { return count; }
    public int[] fps() { return buckets.clone(); }
    public double average() { return (double)count / buckets.length; }

    // Reciprocal of the mean duration of the slowest 1% of completed intervals.
    public double low() {
        if (count < 2) return 0;
        int n = (count - 1 + 99) / 100;
        long[] sorted = intervals();
        Arrays.sort(sorted);
        long total = 0;
        for (int i = 0; i < n; i++) total += sorted[count - 2 - i];
        return (double)SECOND * n / total;
    }

    public double meanMs() {
        if (count < 2) return 0;
        long total = 0;
        for (int i = 0; i < count - 1; i++) total += intervals[i];
        return total / 1e6 / (count - 1);
    }
}
