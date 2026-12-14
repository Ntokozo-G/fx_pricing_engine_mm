package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Log;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import com.fixprice.fix.UtcClock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lays off risk with LPs using the {@link SmartOrderRouter} for price-priority routing
 * and sweep-to-fill across multiple LPs. Tracks up to 3 concurrent hedge orders per symbol.
 * Engine-loop only.
 */
final class AutoHedger {
    private record Hedge(String symbol, String lp, boolean buy, double qty, long sentNanos) {}

    private static final long TIMEOUT_NANOS = 3_000_000_000L;
    private static final long COOLDOWN_NANOS = 1_000_000_000L;
    private static final int MAX_INFLIGHT_PER_SYMBOL = 3;

    private final PricingEngine engine;
    private final SmartOrderRouter router;
    private final Map<String, Hedge> inflight = new HashMap<>();
    private final Map<String, Integer> inflightCount = new HashMap<>();
    private final Map<String, Long> cooldownUntil = new HashMap<>();
    private long clOrdSeq;

    long hedgesSent, hedgesFilled, hedgesRejected, hedgesTimedOut;

    AutoHedger(PricingEngine engine) {
        this.engine = engine;
        this.router = new SmartOrderRouter(engine.book(), engine.config().limits(),
                engine.config().instruments());
    }

    SmartOrderRouter router() { return router; }

    void checkAll() {
        long now = System.nanoTime();
        for (Iterator<Map.Entry<String, Hedge>> it = inflight.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Hedge> e = it.next();
            if (now - e.getValue().sentNanos() > TIMEOUT_NANOS) {
                Hedge h = e.getValue();
                Log.warn("hedger", "no answer to hedge " + e.getKey() + " from " + h.lp());
                router.recordTimeout(h.lp(), h.symbol());
                decrementInflight(h.symbol());
                it.remove();
                hedgesTimedOut++;
            }
        }
        engine.config().instruments().keySet().forEach(this::check);
    }

    void check(String symbol) {
        int count = inflightCount.getOrDefault(symbol, 0);
        if (count >= MAX_INFLIGHT_PER_SYMBOL) return;

        RiskLimits lim = engine.config().limits();
        double pos = engine.positions().qty(symbol);
        if (Math.abs(pos) <= lim.hedgeThreshold()) return;

        long now = System.nanoTime();
        boolean buy = pos < 0;
        double totalQty = Math.abs(pos) - lim.hedgeThreshold();
        double alreadyInflight = inflightQty(symbol, buy);
        double needed = totalQty - alreadyInflight;
        if (needed <= 0) return;

        Set<String> excluded = cooledDownLps(symbol, now);
        for (String clOrdId : inflight.keySet()) {
            Hedge h = inflight.get(clOrdId);
            if (h.symbol().equals(symbol)) excluded.add(h.lp());
        }

        int slotsAvailable = MAX_INFLIGHT_PER_SYMBOL - inflightCount.getOrDefault(symbol, 0);
        if (slotsAvailable <= 0) return;

        List<SmartOrderRouter.Route> routes = router.route(symbol, buy, needed, now, excluded);

        Instrument inst = engine.config().instruments().get(symbol);
        int sent = 0;
        for (SmartOrderRouter.Route route : routes) {
            if (sent >= slotsAvailable) break;

            String clOrdId = "H" + (++clOrdSeq);
            FixMessage order = FixMessage.of(MsgType.NEW_ORDER_SINGLE)
                    .add(Tags.CL_ORD_ID, clOrdId)
                    .add(Tags.SYMBOL, symbol)
                    .add(Tags.SIDE, buy ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                    .add(Tags.ORDER_QTY, (long) route.qty())
                    .add(Tags.ORD_TYPE, 2)
                    .add(Tags.PRICE, inst.format(route.limitPrice()))
                    .add(Tags.TIME_IN_FORCE, 4)
                    .add(Tags.TRANSACT_TIME, UtcClock.now());
            if (!engine.lps().sendOrder(route.lp(), order)) {
                cooldownUntil.put(route.lp() + "|" + symbol, now + COOLDOWN_NANOS);
                continue;
            }
            inflight.put(clOrdId, new Hedge(symbol, route.lp(), buy, route.qty(), now));
            incrementInflight(symbol);
            hedgesSent++;
            sent++;
            Log.info("hedger", String.format("%s %s %,.0f %s @ %s (position %,.0f)",
                    clOrdId, buy ? "BUY" : "SELL", route.qty(), symbol,
                    inst.format(route.limitPrice()), pos) + " -> " + route.lp());
            if (engine.audit() != null) {
                engine.audit().log("HEDGE_SENT", route.lp(), symbol,
                        String.format("%s %s %.0f @ %s id=%s", buy ? "BUY" : "SELL", symbol, route.qty(), inst.format(route.limitPrice()), clOrdId));
            }
        }
    }

    void onExecutionReport(String lp, FixMessage er) {
        Hedge h = inflight.remove(er.get(Tags.CL_ORD_ID));
        if (h == null) return;
        decrementInflight(h.symbol());
        long latencyNanos = System.nanoTime() - h.sentNanos();
        if ("2".equals(er.get(Tags.ORD_STATUS))) {
            double px = er.getDouble(Tags.LAST_PX, 0);
            double qty = er.getDouble(Tags.LAST_QTY, h.qty());
            engine.record(new Trade(Instant.now(), Trade.Kind.HEDGE, lp, er.get(Tags.ORDER_ID),
                    h.symbol(), h.buy(), qty, px));
            router.recordFill(lp, h.symbol(), latencyNanos);
            hedgesFilled++;
            if (engine.audit() != null) {
                engine.audit().log("HEDGE_FILLED", lp, h.symbol(),
                        String.format("%s %.0f @ %.6f id=%s", h.buy() ? "BUY" : "SELL", qty, px, er.get(Tags.CL_ORD_ID)));
            }
        } else {
            router.recordReject(lp, h.symbol());
            hedgesRejected++;
            cooldownUntil.put(lp + "|" + h.symbol(), System.nanoTime() + COOLDOWN_NANOS);
            Log.info("hedger", er.get(Tags.CL_ORD_ID) + " rejected by " + lp + ": " + er.get(Tags.TEXT));
            if (engine.audit() != null) {
                engine.audit().log("HEDGE_REJECTED", lp, h.symbol(),
                        String.format("id=%s reason=%s", er.get(Tags.CL_ORD_ID), er.get(Tags.TEXT)));
            }
        }
        check(h.symbol());
    }

    private double inflightQty(String symbol, boolean buy) {
        double total = 0;
        for (Hedge h : inflight.values()) {
            if (h.symbol().equals(symbol) && h.buy() == buy) total += h.qty();
        }
        return total;
    }

    private Set<String> cooledDownLps(String symbol, long now) {
        Set<String> excluded = new HashSet<>();
        cooldownUntil.forEach((k, until) -> {
            if (until > now && k.endsWith("|" + symbol)) excluded.add(k.substring(0, k.indexOf('|')));
        });
        return excluded;
    }

    private void incrementInflight(String symbol) {
        inflightCount.merge(symbol, 1, Integer::sum);
    }

    private void decrementInflight(String symbol) {
        inflightCount.compute(symbol, (k, v) -> (v == null || v <= 1) ? null : v - 1);
    }
}
