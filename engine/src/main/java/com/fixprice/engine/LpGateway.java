package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.fix.FixApplication;
import com.fixprice.fix.FixConnection;
import com.fixprice.fix.FixInitiator;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Log;
import com.fixprice.fix.SessionConfig;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Our side of the LP connections: one FIX initiator per LP. Subscribes to every pair on logon,
 * feeds LP prices into the aggregated book and routes hedge fills to the hedger. All state changes
 * are posted to the engine loop.
 */
final class LpGateway implements FixApplication, AutoCloseable {
    private final PricingEngine engine;
    private final Map<String, FixInitiator> initiators = new LinkedHashMap<>();

    LpGateway(PricingEngine engine) {
        this.engine = engine;
        EngineConfig cfg = engine.config();
        for (String lp : cfg.lpNames()) {
            initiators.put(lp, new FixInitiator(cfg.lpHost(), cfg.lpPort(),
                    SessionConfig.initiator(cfg.engineCompId(), lp, 30), this));
        }
    }

    void start() {
        initiators.values().forEach(FixInitiator::start);
    }

    boolean allLoggedOn() {
        return initiators.values().stream().allMatch(FixInitiator::isLoggedOn);
    }

    FixInitiator initiator(String lp) { return initiators.get(lp); }

    Map<String, Boolean> statuses() {
        Map<String, Boolean> s = new LinkedHashMap<>();
        initiators.forEach((name, init) -> s.put(name, init.isLoggedOn()));
        return s;
    }

    /** Send an order to one LP. False if that LP is not connected. */
    boolean sendOrder(String lp, FixMessage order) {
        FixInitiator i = initiators.get(lp);
        FixConnection c = i == null ? null : i.connection();
        return c != null && c.send(order);
    }

    @Override
    public void onLogon(FixConnection conn) {
        FixMessage req = FixMessage.of(MsgType.MARKET_DATA_REQUEST)
                .add(Tags.MD_REQ_ID, "MD-" + conn.counterparty())
                .add(Tags.SUBSCRIPTION_REQUEST_TYPE, 1)
                .add(Tags.MARKET_DEPTH, 1)
                .add(Tags.NO_MD_ENTRY_TYPES, 2)
                .add(Tags.MD_ENTRY_TYPE, 0)
                .add(Tags.MD_ENTRY_TYPE, 1)
                .add(Tags.NO_RELATED_SYM, engine.config().instruments().size());
        for (Instrument i : engine.config().instruments().values()) req.add(Tags.SYMBOL, i.symbol());
        conn.send(req);
    }

    @Override
    public void onMessage(FixConnection conn, FixMessage m) {
        String lp = conn.counterparty();
        switch (m.msgType()) {
            case MsgType.MARKET_DATA_SNAPSHOT -> {
                AggregatedBook.Top top = parseTop(m, System.nanoTime());
                String symbol = m.get(Tags.SYMBOL);
                if (top != null) engine.loop().post(() -> engine.book().update(lp, symbol, top));
            }
            case MsgType.EXECUTION_REPORT -> engine.loop().post(() -> engine.hedger().onExecutionReport(lp, m));
            case MsgType.MARKET_DATA_REQUEST_REJECT -> Log.warn("lp-gateway", lp + " rejected market data: " + m.get(Tags.TEXT));
            default -> Log.debug("lp-gateway", "ignoring " + m.msgType() + " from " + lp);
        }
    }

    @Override
    public void onLogout(FixConnection conn, String reason) {
        String lp = conn.counterparty();
        engine.loop().post(() -> engine.book().removeLp(lp));
    }

    /** Read the bid and offer entries out of a MarketDataSnapshot's repeating group. */
    static AggregatedBook.Top parseTop(FixMessage m, long now) {
        double bid = Double.NaN, ask = Double.NaN, bidSize = 0, askSize = 0;
        String type = null;
        for (FixMessage.Field f : m.fields()) {
            switch (f.tag()) {
                case Tags.MD_ENTRY_TYPE -> type = f.value();
                case Tags.MD_ENTRY_PX -> {
                    if ("0".equals(type)) bid = Double.parseDouble(f.value());
                    else if ("1".equals(type)) ask = Double.parseDouble(f.value());
                }
                case Tags.MD_ENTRY_SIZE -> {
                    if ("0".equals(type)) bidSize = Double.parseDouble(f.value());
                    else if ("1".equals(type)) askSize = Double.parseDouble(f.value());
                }
                default -> {}
            }
        }
        if (Double.isNaN(bid) || Double.isNaN(ask) || bid >= ask) return null;
        return new AggregatedBook.Top(bid, bidSize, ask, askSize, now);
    }

    @Override public void close() {
        initiators.values().forEach(FixInitiator::close);
    }
}
