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

final class ClientGateway implements FixApplication, AutoCloseable {
    private record Sub(String reqId, FixConnection conn) {}

    private final PricingEngine engine;
    private final FixAcceptor acceptor;
    private final Map<String, Map<String, Sub>> subs = new HashMap<>();
    private final Map<String, ClientQuote> lastSent = new HashMap<>();
    private final OrderBook orderBook = new OrderBook();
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

    OrderBook orderBook() { return orderBook; }

    @Override
    public void onMessage(FixConnection conn, FixMessage m) {
        switch (m.msgType()) {
            case MsgType.MARKET_DATA_REQUEST -> engine.loop().post(() -> onMarketDataRequest(conn, m));
            case MsgType.NEW_ORDER_SINGLE -> engine.loop().post(() -> onOrder(conn, m));
            case MsgType.ORDER_CANCEL_REQUEST -> engine.loop().post(() -> onOrderCancel(conn, m));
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
            cancelAllForClient(client);
        });
    }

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
        int ordType = (int) order.getLong(Tags.ORD_TYPE, 2);
        int tif = (int) order.getLong(Tags.TIME_IN_FORCE, 4);
        double limitPx = order.getDouble(Tags.PRICE, Double.NaN);
        double stopPx = order.getDouble(Tags.STOP_PX, Double.NaN);
        String ocoId = order.get(Tags.CL_ORD_LINK_ID);

        Instrument inst = engine.config().instruments().get(symbol);
        if (inst == null) { reject(conn, order, "unknown symbol"); return; }
        if (qty <= 0) { reject(conn, order, "invalid quantity"); return; }

        double riskPx = !Double.isNaN(limitPx) ? limitPx : (!Double.isNaN(stopPx) ? stopPx : 0);
        String riskReject = engine.riskManager().checkOrder(client, symbol, clientBuys, qty, riskPx, inst);
        if (riskReject != null) { reject(conn, order, riskReject); return; }

        switch (ordType) {
            case 1 -> handleMarketOrder(conn, order, client, symbol, clientBuys, qty, inst);
            case 2 -> handleLimitOrder(conn, order, client, symbol, clientBuys, qty, limitPx, tif, ocoId, inst);
            case 3 -> handleStopOrder(conn, order, client, symbol, clientBuys, qty, stopPx, tif, ocoId, inst);
            case 4 -> handleStopLimitOrder(conn, order, client, symbol, clientBuys, qty, limitPx, stopPx, tif, ocoId, inst);
            default -> reject(conn, order, "unsupported OrdType " + ordType);
        }
    }

    private void handleMarketOrder(FixConnection conn, FixMessage order, String client, String symbol,
                                   boolean clientBuys, double qty, Instrument inst) {
        ClientQuote q = quote(client, symbol, System.nanoTime());
        if (q == null) { reject(conn, order, "no price"); return; }
        double ourPx = clientBuys ? q.ask() : q.bid();
        fillOrder(conn, order, client, symbol, clientBuys, qty, ourPx, inst);
    }

    private void handleLimitOrder(FixConnection conn, FixMessage order, String client, String symbol,
                                  boolean clientBuys, double qty, double limitPx, int tif,
                                  String ocoId, Instrument inst) {
        if (Double.isNaN(limitPx)) { reject(conn, order, "limit price required"); return; }

        if (tif == 3 || tif == 4) {
            ClientQuote q = quote(client, symbol, System.nanoTime());
            if (q == null) { reject(conn, order, "no price"); return; }
            if (engine.lastLook().shouldReject(client, symbol, clientBuys, q.bid(), q.ask(), inst)) {
                reject(conn, order, "last look"); return;
            }
            double ourPx = clientBuys ? q.ask() : q.bid();
            if (clientBuys ? limitPx < ourPx : limitPx > ourPx) { reject(conn, order, "price moved"); return; }
            fillOrder(conn, order, client, symbol, clientBuys, qty, ourPx, inst);
            return;
        }

        ClientQuote q = quote(client, symbol, System.nanoTime());
        if (q != null) {
            double ourPx = clientBuys ? q.ask() : q.bid();
            if (clientBuys ? limitPx >= ourPx : limitPx <= ourPx) {
                fillOrder(conn, order, client, symbol, clientBuys, qty, ourPx, inst);
                return;
            }
        }

        String orderId = "E" + (++fillSeq);
        WorkingOrder wo = new WorkingOrder(orderId, order.get(Tags.CL_ORD_ID), client, symbol,
                clientBuys, qty, limitPx, Double.NaN, WorkingOrder.Type.LIMIT, tif, ocoId, conn);
        orderBook.add(wo);
        sendAck(conn, order, orderId, qty);
        Log.info("client-gateway", client + " limit " + (clientBuys ? "BUY" : "SELL") +
                " " + symbol + " " + (long) qty + " @ " + inst.format(limitPx) + " added to book");
    }

    private void handleStopOrder(FixConnection conn, FixMessage order, String client, String symbol,
                                 boolean clientBuys, double qty, double stopPx, int tif,
                                 String ocoId, Instrument inst) {
        if (Double.isNaN(stopPx)) { reject(conn, order, "stop price required"); return; }
        String orderId = "E" + (++fillSeq);
        WorkingOrder wo = new WorkingOrder(orderId, order.get(Tags.CL_ORD_ID), client, symbol,
                clientBuys, qty, Double.NaN, stopPx, WorkingOrder.Type.STOP, tif, ocoId, conn);
        orderBook.add(wo);
        sendAck(conn, order, orderId, qty);
        Log.info("client-gateway", client + " stop " + (clientBuys ? "BUY" : "SELL") +
                " " + symbol + " " + (long) qty + " trigger @ " + inst.format(stopPx) + " added to book");
    }

    private void handleStopLimitOrder(FixConnection conn, FixMessage order, String client, String symbol,
                                      boolean clientBuys, double qty, double limitPx, double stopPx,
                                      int tif, String ocoId, Instrument inst) {
        if (Double.isNaN(limitPx)) { reject(conn, order, "limit price required"); return; }
        if (Double.isNaN(stopPx)) { reject(conn, order, "stop price required"); return; }
        String orderId = "E" + (++fillSeq);
        WorkingOrder wo = new WorkingOrder(orderId, order.get(Tags.CL_ORD_ID), client, symbol,
                clientBuys, qty, limitPx, stopPx, WorkingOrder.Type.STOP_LIMIT, tif, ocoId, conn);
        orderBook.add(wo);
        sendAck(conn, order, orderId, qty);
        Log.info("client-gateway", client + " stop-limit " + (clientBuys ? "BUY" : "SELL") +
                " " + symbol + " " + (long) qty + " stop @ " + inst.format(stopPx) +
                " limit @ " + inst.format(limitPx) + " added to book");
    }

    private void fillOrder(FixConnection conn, FixMessage order, String client, String symbol,
                           boolean clientBuys, double qty, double ourPx, Instrument inst) {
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

    private void fillWorkingOrder(WorkingOrder wo, double fillPx, Instrument inst) {
        wo.status = WorkingOrder.Status.FILLED;
        engine.record(new Trade(Instant.now(), Trade.Kind.CLIENT, wo.client, wo.orderId, wo.symbol, !wo.clientBuys, wo.qty, fillPx));
        ordersFilled++;
        if (engine.audit() != null) {
            engine.audit().log("ORDER_FILLED", wo.client, wo.symbol,
                    String.format("%s %.0f @ %s id=%s (working)", wo.clientBuys ? "BUY" : "SELL", wo.qty, inst.format(fillPx), wo.orderId));
        }
        wo.conn.send(FixMessage.of(MsgType.EXECUTION_REPORT)
                .add(Tags.ORDER_ID, wo.orderId)
                .add(Tags.EXEC_ID, wo.orderId + "-F")
                .add(Tags.CL_ORD_ID, wo.clOrdId)
                .add(Tags.SYMBOL, wo.symbol)
                .add(Tags.SIDE, wo.clientBuys ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                .add(Tags.ORDER_QTY, (long) wo.qty)
                .add(Tags.EXEC_TYPE, "F").add(Tags.ORD_STATUS, "2")
                .add(Tags.LAST_QTY, (long) wo.qty).add(Tags.LAST_PX, inst.format(fillPx))
                .add(Tags.CUM_QTY, (long) wo.qty).add(Tags.LEAVES_QTY, 0)
                .add(Tags.AVG_PX, inst.format(fillPx))
                .add(Tags.TRANSACT_TIME, UtcClock.now()));
        engine.hedger().check(wo.symbol);

        WorkingOrder partner = orderBook.cancelOcoPartner(wo);
        if (partner != null) {
            sendCancelReport(partner);
        }
    }

    void checkWorkingOrders() {
        long now = System.nanoTime();
        for (String symbol : engine.config().instruments().keySet()) {
            ClientQuote q = null;
            for (WorkingOrder wo : orderBook.forSymbol(symbol)) {
                if (wo.status != WorkingOrder.Status.WORKING) continue;
                if (q == null) {
                    q = quote(wo.client, symbol, now);
                    if (q == null) break;
                }
                Instrument inst = engine.config().instruments().get(symbol);
                if (wo.isTriggered(q.bid(), q.ask())) {
                    double fillPx = wo.fillPrice(q.bid(), q.ask());
                    fillWorkingOrder(wo, fillPx, inst);
                }
            }
        }
        orderBook.removeCompleted();
    }

    private void onOrderCancel(FixConnection conn, FixMessage m) {
        String client = conn.counterparty();
        String origClOrdId = m.get(Tags.ORIG_CL_ORD_ID);
        String clOrdId = m.get(Tags.CL_ORD_ID);

        if (origClOrdId == null) {
            conn.send(FixMessage.of(MsgType.ORDER_CANCEL_REJECT)
                    .add(Tags.CL_ORD_ID, clOrdId != null ? clOrdId : "")
                    .add(Tags.ORDER_ID, "NONE")
                    .add(Tags.ORD_STATUS, "8")
                    .add(Tags.CXL_REJ_RESPONSE_TO, "1")
                    .add(Tags.TEXT, "missing OrigClOrdID")
                    .add(Tags.TRANSACT_TIME, UtcClock.now()));
            return;
        }

        WorkingOrder cancelled = orderBook.cancel(client, origClOrdId);
        if (cancelled == null) {
            conn.send(FixMessage.of(MsgType.ORDER_CANCEL_REJECT)
                    .add(Tags.CL_ORD_ID, clOrdId != null ? clOrdId : origClOrdId)
                    .add(Tags.ORIG_CL_ORD_ID, origClOrdId)
                    .add(Tags.ORDER_ID, "NONE")
                    .add(Tags.ORD_STATUS, "8")
                    .add(Tags.CXL_REJ_RESPONSE_TO, "1")
                    .add(Tags.TEXT, "unknown or already completed order")
                    .add(Tags.TRANSACT_TIME, UtcClock.now()));
            return;
        }

        sendCancelReport(cancelled);
        if (engine.audit() != null) {
            engine.audit().log("ORDER_CANCELLED", client, cancelled.symbol,
                    "id=" + cancelled.orderId + " clOrdId=" + origClOrdId);
        }
        Log.info("client-gateway", client + " cancelled " + cancelled.orderId);
    }

    private void sendCancelReport(WorkingOrder wo) {
        wo.conn.send(FixMessage.of(MsgType.EXECUTION_REPORT)
                .add(Tags.ORDER_ID, wo.orderId)
                .add(Tags.EXEC_ID, wo.orderId + "-C")
                .add(Tags.CL_ORD_ID, wo.clOrdId)
                .add(Tags.SYMBOL, wo.symbol)
                .add(Tags.SIDE, wo.clientBuys ? Tags.SIDE_BUY : Tags.SIDE_SELL)
                .add(Tags.ORDER_QTY, (long) wo.qty)
                .add(Tags.EXEC_TYPE, "4").add(Tags.ORD_STATUS, "4")
                .add(Tags.CUM_QTY, 0).add(Tags.LEAVES_QTY, 0)
                .add(Tags.AVG_PX, 0)
                .add(Tags.TRANSACT_TIME, UtcClock.now()));
    }

    private void sendAck(FixConnection conn, FixMessage order, String orderId, double qty) {
        conn.send(executionReport(order, orderId)
                .add(Tags.EXEC_TYPE, "0").add(Tags.ORD_STATUS, "0")
                .add(Tags.CUM_QTY, 0).add(Tags.LEAVES_QTY, (long) qty)
                .add(Tags.AVG_PX, 0)
                .add(Tags.TRANSACT_TIME, UtcClock.now()));
    }

    private void cancelAllForClient(String client) {
        for (WorkingOrder wo : orderBook.forClient(client)) {
            wo.status = WorkingOrder.Status.CANCELLED;
            Log.info("client-gateway", "cancelled " + wo.orderId + " on logout of " + client);
        }
        orderBook.removeCompleted();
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
