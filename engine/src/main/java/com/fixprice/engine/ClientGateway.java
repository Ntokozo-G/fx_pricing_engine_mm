package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.engine.pricing.ClientQuote;
import com.fixprice.engine.pricing.ClientTier;
import com.fixprice.engine.pricing.PricingContext;
import com.fixprice.fix.FixAcceptor;
import com.fixprice.fix.FixApplication;
import com.fixprice.fix.FixConnection;
import com.fixprice.fix.FixMessage;
import com.fixprice.fix.Log;
import com.fixprice.fix.SessionConfig;
import com.fixprice.fix.Tags;
import com.fixprice.fix.Tags.MsgType;
import com.fixprice.fix.UtcClock;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where clients connect. Streams each client its own price per pair (tier markup plus inventory
 * skew, from the configured pricer) and fills their orders as principal: the market maker takes
 * the trade onto its own book, then the hedger decides whether to lay it off with an LP.
 */
final class ClientGateway implements FixApplication, AutoCloseable {
    private record Sub(String reqId, FixConnection conn) {}

    private final PricingEngine engine;
    private final FixAcceptor acceptor;
    /** clientId -> symbol -> subscription. Engine-loop only. */
    private final Map<String, Map<String, Sub>> subs = new HashMap<>();
    /** clientId|symbol -> last quote sent. Engine-loop only. */
    private final Map<String, ClientQuote> lastSent = new HashMap<>();
    private long quoteSeq;
    private long fillSeq;

    long ordersReceived, ordersFilled, ordersRejected, quotesSent;
    final Map<String, Long> rejectReasons = new LinkedHashMap<>();

    ClientGateway(PricingEngine engine) {
        this.engine = engine;
        EngineConfig cfg = engine.config();
        List<SessionConfig> sessions = new ArrayList<>();
        for (String client : cfg.clients().keySet()) sessions.add(SessionConfig.acceptor(cfg.engineCompId(), client));
        this.acceptor = new FixAcceptor(cfg.clientPort(), sessions, this);
    }

    void start() throws IOException {
        acceptor.start();
    }

    int port() { return acceptor.localPort(); }

    // ------------------------------------------------------------ FIX callbacks (reader threads)

    @Override
    public void onMessage(FixConnection conn, FixMessage m) {
        switch (m.msgType()) {
            case MsgType.MARKET_DATA_REQUEST -> engine.loop().post(() -> onMarketDataRequest(conn, m));
            case MsgType.NEW_ORDER_SINGLE -> engine.loop().post(() -> onOrder(conn, m));
            default -> Log.debug("client-gateway", "ignoring " + m.msgType() + " from " + conn.counterparty());
        }
    }

    @Override
    public void onLogout(FixConnection conn, String reason) {
        String client = conn.counterparty();
        engine.loop().post(() -> {
            subs.remove(client);
            lastSent.keySet().removeIf(k -> k.startsWith(client + "|"));
            engine.lastLook().removeClient(client);
        });
    }

    // ------------------------------------------------------------ engine loop

    private void onMarketDataRequest(FixConnection conn, FixMessage m) {
        String client = conn.counterparty();
        String reqId = m.get(Tags.MD_REQ_ID);
        List<String> symbols = new ArrayList<>();
        for (FixMessage.Field f : m.fields()) if (f.tag() == Tags.SYMBOL) symbols.add(f.value());

        if ("2".equals(m.get(Tags.SUBSCRIPTION_REQUEST_TYPE))) {
            Map<String, Sub> mine = subs.getOrDefault(client, Map.of());
            mine.values().removeIf(s -> s.reqId().equals(reqId));
            return;
        }
        for (String s : symbols) {
            if (!engine.config().instruments().containsKey(s)) {
                conn.send(FixMessage.of(MsgType.MARKET_DATA_REQUEST_REJECT)
                        .add(Tags.MD_REQ_ID, reqId).add(Tags.MD_REQ_REJ_REASON, 0)
                        .add(Tags.TEXT, "unknown symbol " + s));
                return;
            }
        }
        Map<String, Sub> mine = subs.computeIfAbsent(client, c -> new LinkedHashMap<>());
        for (String s : symbols) mine.put(s, new Sub(reqId, conn));
        Log.info("client-gateway", client + " subscribed to " + symbols);
    }

    /** Publish every subscription whose price changed. Runs every publishMillis (conflation). */
    void publishAll() {
        long now = System.nanoTime();
        for (Map.Entry<String, Map<String, Sub>> c : subs.entrySet()) {
            for (Map.Entry<String, Sub> e : c.getValue().entrySet()) {
                String client = c.getKey(), symbol = e.getKey();
                ClientQuote q = quote(client, symbol, now);
                String key = client + "|" + symbol;
                if (q == null || q.equals(lastSent.get(key))) continue;
                Instrument inst = engine.config().instruments().get(symbol);
                long id = ++quoteSeq;
                boolean ok = e.getValue().conn().send(FixMessage.of(MsgType.MARKET_DATA_SNAPSHOT)
                        .add(Tags.MD_REQ_ID, e.getValue().reqId())
                        .add(Tags.SYMBOL, symbol)
                        .add(Tags.NO_MD_ENTRIES, 2)
                        .add(Tags.MD_ENTRY_TYPE, 0).add(Tags.MD_ENTRY_PX, inst.format(q.bid()))
                        .add(Tags.MD_ENTRY_SIZE, (long) engine.config().limits().maxClientOrder())
                        .add(Tags.MD_ENTRY_ID, "Q" + id + "B")
                        .add(Tags.MD_ENTRY_TYPE, 1).add(Tags.MD_ENTRY_PX, inst.format(q.ask()))
                        .add(Tags.MD_ENTRY_SIZE, (long) engine.config().limits().maxClientOrder())
                        .add(Tags.MD_ENTRY_ID, "Q" + id + "A"));
                if (ok) {
                    lastSent.put(key, q);
                    engine.lastLook().recordSentPrice(client, symbol, q.bid(), q.ask());
                    quotesSent++;
                }
            }
        }
    }

    /** This client's current price for a pair, or null if we cannot quote. */
    ClientQuote quote(String client, String symbol, long now) {
        AggregatedBook.Best best = engine.book().best(symbol, now);
        if (best == null) return null;
        Instrument inst = engine.config().instruments().get(symbol);
        ClientTier tier = engine.config().clients().get(client);
        double vol = engine.volatilityTracker().volatility(symbol);
        PricingContext ctx = new PricingContext(inst, client, tier, best.bid(), best.ask(),
                engine.book().lpCount(symbol, now), engine.positions().qty(symbol), engine.config().limits(), vol);
        ClientQuote q = engine.config().pricer().price(ctx);
        if (q == null) return null;
        q = new ClientQuote(inst.round(q.bid()), inst.round(q.ask()));
        return q.bid() < q.ask() ? q : null;
    }

    private void onOrder(FixConnection conn, FixMessage order) {
        ordersReceived++;
        String client = conn.counterparty();
        String symbol = order.get(Tags.SYMBOL);
        boolean clientBuys = Tags.SIDE_BUY.equals(order.get(Tags.SIDE));
        double qty = order.getDouble(Tags.ORDER_QTY, 0);
        double limit = order.getDouble(Tags.PRICE, Double.NaN);

        Instrument inst = engine.config().instruments().get(symbol);
        if (inst == null) { reject(conn, order, "unknown symbol"); return; }
        if (qty <= 0) { reject(conn, order, "invalid quantity"); return; }
        if (Double.isNaN(limit)) { reject(conn, order, "limit price required"); return; }

        String riskReject = engine.riskManager().checkOrder(client, symbol, clientBuys, qty, limit, inst);
        if (riskReject != null) { reject(conn, order, riskReject); return; }

        ClientQuote q = quote(client, symbol, System.nanoTime());
        if (q == null) { reject(conn, order, "no price"); return; }
        if (engine.lastLook().shouldReject(client, symbol, clientBuys, q.bid(), q.ask(), inst)) {
            reject(conn, order, "last look"); return;
        }
        double ourPx = clientBuys ? q.ask() : q.bid();
        if (clientBuys ? limit < ourPx : limit > ourPx) { reject(conn, order, "price moved"); return; }

        // Fill as principal at our current price (never worse than the client's limit).
        String orderId = "E" + (++fillSeq);
        engine.record(new Trade(Instant.now(), Trade.Kind.CLIENT, client, orderId, symbol, !clientBuys, qty, ourPx));
        ordersFilled++;
        if (engine.audit() != null) {
            engine.audit().log("ORDER_FILLED", client, symbol,
                    String.format("%s %.0f @ %s id=%s", clientBuys ? "BUY" : "SELL", qty, inst.format(ourPx), orderId));
        }
        conn.send(executionReport(order, orderId)
                .add(Tags.EXEC_TYPE, "F").add(Tags.ORD_STATUS, "2")
                .add(Tags.LAST_QTY, order.get(Tags.ORDER_QTY)).add(Tags.LAST_PX, inst.format(ourPx))
                .add(Tags.CUM_QTY, order.get(Tags.ORDER_QTY)).add(Tags.LEAVES_QTY, 0)
                .add(Tags.AVG_PX, inst.format(ourPx))
                .add(Tags.TRANSACT_TIME, UtcClock.now()));
        engine.hedger().check(symbol);
    }

    private void reject(FixConnection conn, FixMessage order, String reason) {
        ordersRejected++;
        rejectReasons.merge(reason, 1L, Long::sum);
        if (engine.audit() != null) {
            engine.audit().log("ORDER_REJECTED", conn.counterparty(), order.get(Tags.SYMBOL), reason);
        }
        conn.send(executionReport(order, "E" + (++fillSeq))
                .add(Tags.EXEC_TYPE, "8").add(Tags.ORD_STATUS, "8")
                .add(Tags.CUM_QTY, 0).add(Tags.LEAVES_QTY, 0).add(Tags.AVG_PX, 0)
                .add(Tags.TEXT, reason)
                .add(Tags.TRANSACT_TIME, UtcClock.now()));
    }

    private static FixMessage executionReport(FixMessage order, String orderId) {
        return FixMessage.of(MsgType.EXECUTION_REPORT)
                .add(Tags.ORDER_ID, orderId)
                .add(Tags.EXEC_ID, orderId + "-1")
                .add(Tags.CL_ORD_ID, order.get(Tags.CL_ORD_ID))
                .add(Tags.SYMBOL, order.get(Tags.SYMBOL))
                .add(Tags.SIDE, order.get(Tags.SIDE))
                .add(Tags.ORDER_QTY, order.get(Tags.ORDER_QTY));
    }

    @Override public void close() {
        acceptor.close();
    }
}
