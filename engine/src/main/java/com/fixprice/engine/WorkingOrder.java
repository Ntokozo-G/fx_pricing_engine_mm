package com.fixprice.engine;

import com.fixprice.fix.FixConnection;

public final class WorkingOrder {
    public enum Status { NEW, WORKING, FILLED, CANCELLED, EXPIRED }
    public enum Type { LIMIT, STOP, STOP_LIMIT }

    public final String orderId;
    public final String clOrdId;
    public final String client;
    public final String symbol;
    public final boolean clientBuys;
    public final double qty;
    public final double limitPrice;
    public final double stopPrice;
    public final Type type;
    public final int timeInForce;
    public final long createdNanos;
    public final String ocoId;
    final FixConnection conn;
    public volatile Status status;
    private boolean stopTriggered;

    WorkingOrder(String orderId, String clOrdId, String client, String symbol,
                 boolean clientBuys, double qty, double limitPrice, double stopPrice,
                 Type type, int timeInForce, String ocoId, FixConnection conn) {
        this.orderId = orderId;
        this.clOrdId = clOrdId;
        this.client = client;
        this.symbol = symbol;
        this.clientBuys = clientBuys;
        this.qty = qty;
        this.limitPrice = limitPrice;
        this.stopPrice = stopPrice;
        this.type = type;
        this.timeInForce = timeInForce;
        this.createdNanos = System.nanoTime();
        this.ocoId = ocoId;
        this.conn = conn;
        this.status = Status.NEW;
        this.stopTriggered = false;
    }

    boolean isTriggered(double bid, double ask) {
        return switch (type) {
            case LIMIT -> clientBuys ? ask <= limitPrice : bid >= limitPrice;
            case STOP -> clientBuys ? ask >= stopPrice : bid <= stopPrice;
            case STOP_LIMIT -> {
                if (!stopTriggered) {
                    stopTriggered = clientBuys ? ask >= stopPrice : bid <= stopPrice;
                    yield stopTriggered && (clientBuys ? ask <= limitPrice : bid >= limitPrice);
                }
                yield clientBuys ? ask <= limitPrice : bid >= limitPrice;
            }
        };
    }

    double fillPrice(double bid, double ask) {
        return switch (type) {
            case LIMIT -> clientBuys ? ask : bid;
            case STOP -> clientBuys ? ask : bid;
            case STOP_LIMIT -> clientBuys ? ask : bid;
        };
    }
}
