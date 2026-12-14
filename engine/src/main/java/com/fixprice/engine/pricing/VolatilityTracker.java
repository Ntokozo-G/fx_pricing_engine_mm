package com.fixprice.engine.pricing;

import java.util.HashMap;
import java.util.Map;

/**
 * Rolling volatility per symbol, measured as standard deviation of recent mid-price
 * changes in pips. Engine-loop only.
 */
public final class VolatilityTracker {
    private final int windowSize;
    private final Map<String, RingBuffer> buffers = new HashMap<>();

    public VolatilityTracker(int windowSize) {
        this.windowSize = windowSize;
    }

    public void update(String symbol, double mid, double pipSize) {
        buffers.computeIfAbsent(symbol, s -> new RingBuffer(windowSize)).add(mid, pipSize);
    }

    public double volatility(String symbol) {
        RingBuffer buf = buffers.get(symbol);
        return buf == null ? 0 : buf.stdDevPips();
    }

    private static final class RingBuffer {
        private final double[] mids;
        private int head;
        private int count;
        private double lastMid = Double.NaN;
        private final double[] changes;
        private int changeHead;
        private int changeCount;

        RingBuffer(int capacity) {
            this.mids = new double[capacity];
            this.changes = new double[capacity];
        }

        void add(double mid, double pipSize) {
            if (!Double.isNaN(lastMid) && pipSize > 0) {
                double changePips = (mid - lastMid) / pipSize;
                changes[changeHead] = changePips;
                changeHead = (changeHead + 1) % changes.length;
                if (changeCount < changes.length) changeCount++;
            }
            lastMid = mid;
            mids[head] = mid;
            head = (head + 1) % mids.length;
            if (count < mids.length) count++;
        }

        double stdDevPips() {
            if (changeCount < 3) return 0;
            double sum = 0, sumSq = 0;
            int start = (changeHead - changeCount + changes.length) % changes.length;
            for (int i = 0; i < changeCount; i++) {
                double v = changes[(start + i) % changes.length];
                sum += v;
                sumSq += v * v;
            }
            double mean = sum / changeCount;
            double variance = sumSq / changeCount - mean * mean;
            return variance > 0 ? Math.sqrt(variance) : 0;
        }
    }
}
