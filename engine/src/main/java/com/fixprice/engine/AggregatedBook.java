package com.fixprice.engine;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Top of book from every LP, per currency pair, and the best bid and ask across them.
 * Quotes older than the stale limit are ignored. Engine-loop only.
 */
public final class AggregatedBook {

    public record Top(double bid, double bidSize, double ask, double askSize, long nanos) {}

    /** Best prices across LPs. bidLp/askLp say who to hedge with. */
    public record Best(double bid, String bidLp, double ask, String askLp) {
        public double mid() { return (bid + ask) / 2; }
    }

    private final Map<String, Map<String, Top>> bySymbol = new HashMap<>();
    private final long staleNanos;

    public AggregatedBook(long staleMillis) {
        this.staleNanos = staleMillis * 1_000_000L;
    }

    public void update(String lp, String symbol, Top top) {
        bySymbol.computeIfAbsent(symbol, s -> new HashMap<>()).put(lp, top);
    }

    public void removeLp(String lp) {
        bySymbol.values().forEach(m -> m.remove(lp));
    }

    /** Best bid and ask, skipping stale quotes and any LP in {@code exclude}. Null if none. */
    public Best best(String symbol, long now, Set<String> exclude) {
        Map<String, Top> lps = bySymbol.get(symbol);
        if (lps == null) return null;
        double bid = Double.NEGATIVE_INFINITY, ask = Double.POSITIVE_INFINITY;
        String bidLp = null, askLp = null;
        for (Map.Entry<String, Top> e : lps.entrySet()) {
            Top t = e.getValue();
            if (now - t.nanos() > staleNanos || exclude.contains(e.getKey())) continue;
            if (t.bid() > bid) { bid = t.bid(); bidLp = e.getKey(); }
            if (t.ask() < ask) { ask = t.ask(); askLp = e.getKey(); }
        }
        if (bidLp == null || askLp == null) return null;
        return new Best(bid, bidLp, ask, askLp);
    }

    public Best best(String symbol, long now) {
        return best(symbol, now, Set.of());
    }

    public Map<String, Map<String, Top>> raw() { return bySymbol; }

    public int lpCount(String symbol, long now) {
        Map<String, Top> lps = bySymbol.get(symbol);
        if (lps == null) return 0;
        return (int) lps.values().stream().filter(t -> now - t.nanos() <= staleNanos).count();
    }
}
