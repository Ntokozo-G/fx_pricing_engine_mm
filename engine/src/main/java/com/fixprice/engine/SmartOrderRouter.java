package com.fixprice.engine;

import com.fixprice.common.Instrument;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Routes hedge orders across LPs by price priority with performance-based deprioritization.
 * Supports sweep-to-fill: splits large orders across multiple LPs. Engine-loop only.
 */
public final class SmartOrderRouter {

    public record LpScore(String lp, long fillCount, long rejectCount, long totalLatencyNanos,
                           double avgLatencyMs, double fillRate) {}

    public record Route(String lp, double qty, double limitPrice) {}

    private static final double MIN_FILL_RATE = 0.30;
    private static final int MAX_ROUTES = 3;

    private final AggregatedBook book;
    private final RiskLimits limits;
    private final Map<String, Instrument> instruments;

    private final Map<String, long[]> stats = new HashMap<>(); // lp -> [fills, rejects, totalLatencyNanos]

    public SmartOrderRouter(AggregatedBook book, RiskLimits limits, Map<String, Instrument> instruments) {
        this.book = book;
        this.limits = limits;
        this.instruments = instruments;
    }

    /**
     * Given a symbol and desired qty, return an ordered list of Routes across LPs.
     * @param symbol  the currency pair
     * @param buy     true if we need to buy base currency
     * @param qty     total quantity needed
     * @param now     current nanoTime
     * @param excludeLps LPs to exclude (e.g. on cooldown)
     */
    public List<Route> route(String symbol, boolean buy, double qty, long now, Set<String> excludeLps) {
        Map<String, AggregatedBook.Top> lps = book.raw().get(symbol);
        if (lps == null || lps.isEmpty()) return List.of();

        Instrument inst = instruments.get(symbol);
        if (inst == null) return List.of();
        double slip = limits.hedgeSlippagePips() * inst.pipSize();

        long staleNanos = 2000L * 1_000_000L;
        List<LpQuoteEntry> candidates = new ArrayList<>();
        for (Map.Entry<String, AggregatedBook.Top> e : lps.entrySet()) {
            String lp = e.getKey();
            if (excludeLps.contains(lp)) continue;
            AggregatedBook.Top t = e.getValue();
            if (now - t.nanos() > staleNanos) continue;
            double price = buy ? t.ask() : t.bid();
            if (price <= 0) continue;
            double fillRate = fillRateFor(lp);
            candidates.add(new LpQuoteEntry(lp, price, t, fillRate));
        }

        if (candidates.isEmpty()) return List.of();

        // Partition: reliable LPs sorted by price, then unreliable LPs sorted by price
        List<LpQuoteEntry> reliable = new ArrayList<>();
        List<LpQuoteEntry> unreliable = new ArrayList<>();
        for (LpQuoteEntry c : candidates) {
            long[] s = stats.get(c.lp);
            long total = s != null ? s[0] + s[1] : 0;
            if (total >= 5 && c.fillRate < MIN_FILL_RATE) {
                unreliable.add(c);
            } else {
                reliable.add(c);
            }
        }

        Comparator<LpQuoteEntry> priceSort = buy
                ? Comparator.comparingDouble(LpQuoteEntry::price)            // lowest ask first
                : Comparator.comparingDouble(LpQuoteEntry::price).reversed(); // highest bid first
        reliable.sort(priceSort);
        unreliable.sort(priceSort);

        List<LpQuoteEntry> ordered = new ArrayList<>(reliable);
        ordered.addAll(unreliable);

        List<Route> routes = new ArrayList<>();
        double remaining = qty;
        for (LpQuoteEntry entry : ordered) {
            if (remaining <= 0 || routes.size() >= MAX_ROUTES) break;
            double clip = Math.floor(Math.min(remaining, limits.maxHedgeClip()) / 1000) * 1000;
            if (clip <= 0) break;
            double limitPrice = buy ? entry.price + slip : entry.price - slip;
            routes.add(new Route(entry.lp, clip, limitPrice));
            remaining -= clip;
        }

        return routes;
    }

    public void recordFill(String lp, String symbol, long latencyNanos) {
        long[] s = stats.computeIfAbsent(lp, k -> new long[3]);
        s[0]++;
        s[2] += latencyNanos;
    }

    public void recordReject(String lp, String symbol) {
        long[] s = stats.computeIfAbsent(lp, k -> new long[3]);
        s[1]++;
    }

    public void recordTimeout(String lp, String symbol) {
        long[] s = stats.computeIfAbsent(lp, k -> new long[3]);
        s[1]++;
    }

    public Map<String, LpScore> lpScores() {
        Map<String, LpScore> result = new HashMap<>();
        for (Map.Entry<String, long[]> e : stats.entrySet()) {
            long[] s = e.getValue();
            long fills = s[0], rejects = s[1], totalNanos = s[2];
            long total = fills + rejects;
            double avgMs = fills > 0 ? (totalNanos / (double) fills) / 1_000_000.0 : 0;
            double rate = total > 0 ? fills / (double) total : 1.0;
            result.put(e.getKey(), new LpScore(e.getKey(), fills, rejects, totalNanos, avgMs, rate));
        }
        return result;
    }

    private double fillRateFor(String lp) {
        long[] s = stats.get(lp);
        if (s == null) return 1.0;
        long total = s[0] + s[1];
        return total > 0 ? s[0] / (double) total : 1.0;
    }

    private record LpQuoteEntry(String lp, double price, AggregatedBook.Top top, double fillRate) {}
}
