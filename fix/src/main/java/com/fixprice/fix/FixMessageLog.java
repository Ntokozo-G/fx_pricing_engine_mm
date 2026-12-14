package com.fixprice.fix;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Captures FIX messages flowing through connections for the web dashboard.
 * Thread-safe; called from FIX reader/writer threads.
 */
public final class FixMessageLog {

    public record Entry(long id, long timestamp, String session, String direction,
                        String msgType, String msgTypeName, String sender, String target,
                        long seqNum, String summary, String raw) {}

    private static final int MAX = 2000;
    private static final ConcurrentLinkedDeque<Entry> entries = new ConcurrentLinkedDeque<>();
    private static final AtomicLong nextId = new AtomicLong(1);
    private static volatile boolean enabled = false;

    private FixMessageLog() {}

    public static void enable() { enabled = true; }

    public static void record(String session, String direction, FixMessage msg) {
        if (!enabled) return;
        String sender = msg.get(Tags.SENDER_COMP_ID);
        String target = msg.get(Tags.TARGET_COMP_ID);
        long seq = msg.getLong(Tags.MSG_SEQ_NUM, 0);
        entries.addLast(new Entry(
                nextId.getAndIncrement(), System.currentTimeMillis(), session, direction,
                msg.msgType(), describeMsgType(msg.msgType()), sender, target,
                seq, buildSummary(msg), msg.toPipeString()));
        while (entries.size() > MAX) entries.pollFirst();
    }

    public static List<Entry> since(long afterId, int max) {
        List<Entry> result = new ArrayList<>();
        for (Entry e : entries) {
            if (e.id() > afterId) {
                result.add(e);
                if (result.size() >= max) break;
            }
        }
        return result;
    }

    private static String describeMsgType(String t) {
        return switch (t) {
            case Tags.MsgType.HEARTBEAT -> "Heartbeat";
            case Tags.MsgType.TEST_REQUEST -> "TestRequest";
            case Tags.MsgType.RESEND_REQUEST -> "ResendRequest";
            case Tags.MsgType.REJECT -> "Reject";
            case Tags.MsgType.SEQUENCE_RESET -> "SequenceReset";
            case Tags.MsgType.LOGOUT -> "Logout";
            case Tags.MsgType.EXECUTION_REPORT -> "ExecutionReport";
            case Tags.MsgType.LOGON -> "Logon";
            case Tags.MsgType.NEW_ORDER_SINGLE -> "NewOrderSingle";
            case Tags.MsgType.MARKET_DATA_REQUEST -> "MarketDataRequest";
            case Tags.MsgType.MARKET_DATA_SNAPSHOT -> "MarketDataSnapshot";
            case Tags.MsgType.MARKET_DATA_REQUEST_REJECT -> "MDReqReject";
            default -> "MsgType(" + t + ")";
        };
    }

    private static String buildSummary(FixMessage msg) {
        String type = msg.msgType();
        String symbol = msg.get(Tags.SYMBOL);
        return switch (type) {
            case Tags.MsgType.MARKET_DATA_SNAPSHOT -> {
                String bid = null, ask = null, mdType = null;
                for (FixMessage.Field f : msg.fields()) {
                    if (f.tag() == Tags.MD_ENTRY_TYPE) mdType = f.value();
                    else if (f.tag() == Tags.MD_ENTRY_PX) {
                        if ("0".equals(mdType)) bid = f.value();
                        else if ("1".equals(mdType)) ask = f.value();
                    }
                }
                yield (symbol != null ? symbol : "") +
                        (bid != null ? " bid=" + bid : "") +
                        (ask != null ? " ask=" + ask : "");
            }
            case Tags.MsgType.NEW_ORDER_SINGLE -> {
                String side = Tags.SIDE_BUY.equals(msg.get(Tags.SIDE)) ? "BUY" : "SELL";
                yield side + " " + msg.get(Tags.ORDER_QTY) + " " +
                        (symbol != null ? symbol : "") + " @ " + msg.get(Tags.PRICE);
            }
            case Tags.MsgType.EXECUTION_REPORT -> {
                String execType = msg.get(Tags.EXEC_TYPE);
                String side = Tags.SIDE_BUY.equals(msg.get(Tags.SIDE)) ? "BUY" : "SELL";
                if ("F".equals(execType)) {
                    yield "FILL " + side + " " + msg.get(Tags.LAST_QTY) + " " +
                            (symbol != null ? symbol : "") + " @ " + msg.get(Tags.LAST_PX);
                } else if ("8".equals(execType)) {
                    yield "REJECT " + (symbol != null ? symbol : "") + ": " + msg.get(Tags.TEXT);
                } else {
                    yield (symbol != null ? symbol : "");
                }
            }
            case Tags.MsgType.MARKET_DATA_REQUEST -> {
                List<String> syms = new ArrayList<>();
                for (FixMessage.Field f : msg.fields()) if (f.tag() == Tags.SYMBOL) syms.add(f.value());
                yield syms.isEmpty() ? "subscribe" : String.join(", ", syms);
            }
            case Tags.MsgType.LOGON -> "HeartBtInt=" + msg.get(Tags.HEART_BT_INT);
            case Tags.MsgType.LOGOUT -> {
                String text = msg.get(Tags.TEXT);
                yield text != null ? text : "";
            }
            default -> "";
        };
    }
}
