package com.winlator.cmod.core;

import com.winlator.cmod.core.LaunchReportLogRouter.Source;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** A single FIFO preserves pipe order even when only reserved error capacity remains. */
final class LaunchOutputQueue {
    private static final int MAX_LINES = 32768, MAX_CHARS = 6 * 1024 * 1024;
    private final ArrayDeque<Line> queue = new ArrayDeque<>();
    private final EnumMap<Source, Long> losses = new EnumMap<>(Source.class);
    private final LaunchReportLogRouter droppedRouter = new LaunchReportLogRouter();
    private int chars, peak;
    private boolean sealed;

    static final class Line {
        final long streamId, elapsedMs;
        final String text;
        Line(long streamId, long elapsedMs, String text) {
            this.streamId = streamId; this.elapsedMs = elapsedMs; this.text = text;
        }
    }

    synchronized boolean offer(long stream, long ms, String text) {
        if (sealed) return false;
        int size = queue.size(), next = chars + text.length();
        if ((size >= MAX_LINES || next > MAX_CHARS) &&
                (size >= MAX_LINES + 512 || next > MAX_CHARS + 262144 || !LaunchDiagnosis.urgent(text))) {
            losses.merge(droppedRouter.source(stream, text), 1L, Long::sum);
        } else {
            queue.addLast(new Line(stream, ms, text));
            chars = next;
            peak = Math.max(peak, queue.size());
        }
        return queue.size() >= 128;
    }

    synchronized int size() { return queue.size(); }
    synchronized void seal() { sealed = true; }
    synchronized void stats(LaunchReportStore store) { store.captureStats(peak, losses); }
    synchronized List<Line> take(int limit) {
        List<Line> batch = new ArrayList<>(Math.min(limit, queue.size()));
        while (!queue.isEmpty() && batch.size() < limit) {
            Line line = queue.removeFirst();
            chars -= line.text.length();
            batch.add(line);
        }
        return batch;
    }
}
