package com.winlator.cmod.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class BenchmarkFramesTest {
    @Test public void separatesInputFromOriginalAndGeneratedOutput() {
        BenchmarkFrames f = new BenchmarkFrames(100, 2);
        f.accept(Long.MAX_VALUE - 99);
        f.accept(Long.MAX_VALUE - 100);
        f.accept(-101);
        f.accept(102);
        f.accept(-2000000100L);
        assertArrayEquals(new int[]{1,0}, f.input());
        assertArrayEquals(new int[]{1,0}, f.generated());
        assertArrayEquals(new int[]{2,0}, f.fps());
    }

    @Test public void checkpointPreservesChronologicalOrderWithoutFollowingLiveFrames() {
        BenchmarkFrames f = new BenchmarkFrames(0, 2);
        f.add(0); f.add(600000000); f.add(610000000);
        BenchmarkFrames saved = f.snapshot();
        f.add(1100000000);
        saved.low();
        assertArrayEquals(new long[]{600000000,10000000}, saved.intervals());
        assertArrayEquals(new double[]{600,0}, saved.peaks(), 0.001);
        assertEquals(4, f.count());
    }
    @Test public void respectsBoundariesAndEmptySeconds() {
        BenchmarkFrames f = new BenchmarkFrames(100, 3);
        f.add(99);
        f.add(100);
        f.add(100);
        f.add(2000000100L);
        f.add(3000000100L);
        assertArrayEquals(new int[]{1, 0, 1}, f.fps());
        assertEquals(2.0 / 3, f.average(), 1e-6);
        assertEquals(2000, f.meanMs(), 1e-6);
        assertEquals(0.5, f.low(), 1e-6);
    }

    @Test public void slowestPercentUsesMeanInterval() {
        BenchmarkFrames f = new BenchmarkFrames(0, 3);
        for (int i = 0; i <= 198; i++) f.add(i * 10000000L);
        f.add(2020000000L);
        f.add(2080000000L);
        assertEquals(20, f.low(), 1e-6);
        assertEquals(10.4, f.meanMs(), 1e-6);
    }

    @Test public void highRefreshRateExpandsBuffer() {
        BenchmarkFrames f = new BenchmarkFrames(0, 1);
        for (int i = 0; i < 250; i++) f.add(i * 4000000L);
        assertEquals(250, f.average(), 1e-6);
        assertEquals(250, f.low(), 1e-6);
    }
}
