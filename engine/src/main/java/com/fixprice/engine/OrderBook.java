package com.fixprice.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class OrderBook {
    private final Map<String, WorkingOrder> byOrderId = new HashMap<>();
    private final Map<String, WorkingOrder> byClOrdId = new HashMap<>();
    private final Map<String, List<WorkingOrder>> bySymbol = new HashMap<>();

    WorkingOrder add(WorkingOrder order) {
        byOrderId.put(order.orderId, order);
        byClOrdId.put(order.client + "|" + order.clOrdId, order);
        bySymbol.computeIfAbsent(order.symbol, s -> new ArrayList<>()).add(order);
        order.status = WorkingOrder.Status.WORKING;
        return order;
    }

    WorkingOrder cancel(String client, String origClOrdId) {
        WorkingOrder o = byClOrdId.get(client + "|" + origClOrdId);
        if (o == null || o.status == WorkingOrder.Status.FILLED || o.status == WorkingOrder.Status.CANCELLED) {
            return null;
        }
        o.status = WorkingOrder.Status.CANCELLED;
        return o;
    }

    WorkingOrder cancelOcoPartner(WorkingOrder filled) {
        if (filled.ocoId == null) return null;
        for (WorkingOrder o : bySymbol.getOrDefault(filled.symbol, List.of())) {
            if (o != filled && filled.ocoId.equals(o.ocoId)
                    && o.status != WorkingOrder.Status.FILLED
                    && o.status != WorkingOrder.Status.CANCELLED) {
                o.status = WorkingOrder.Status.CANCELLED;
                return o;
            }
        }
        for (var list : bySymbol.values()) {
            for (WorkingOrder o : list) {
                if (o != filled && filled.ocoId.equals(o.ocoId)
                        && o.status != WorkingOrder.Status.FILLED
                        && o.status != WorkingOrder.Status.CANCELLED) {
                    o.status = WorkingOrder.Status.CANCELLED;
                    return o;
                }
            }
        }
        return null;
    }

    List<WorkingOrder> forSymbol(String symbol) {
        return bySymbol.getOrDefault(symbol, List.of());
    }

    List<WorkingOrder> forClient(String client) {
        List<WorkingOrder> result = new ArrayList<>();
        for (WorkingOrder o : byOrderId.values()) {
            if (o.client.equals(client) && o.status == WorkingOrder.Status.WORKING) {
                result.add(o);
            }
        }
        return result;
    }

    void removeCompleted() {
        byOrderId.values().removeIf(o -> o.status == WorkingOrder.Status.FILLED
                || o.status == WorkingOrder.Status.CANCELLED
                || o.status == WorkingOrder.Status.EXPIRED);
        byClOrdId.values().removeIf(o -> o.status == WorkingOrder.Status.FILLED
                || o.status == WorkingOrder.Status.CANCELLED
                || o.status == WorkingOrder.Status.EXPIRED);
        for (var list : bySymbol.values()) {
            list.removeIf(o -> o.status == WorkingOrder.Status.FILLED
                    || o.status == WorkingOrder.Status.CANCELLED
                    || o.status == WorkingOrder.Status.EXPIRED);
        }
    }

    int size() {
        return (int) byOrderId.values().stream()
                .filter(o -> o.status == WorkingOrder.Status.WORKING || o.status == WorkingOrder.Status.NEW)
                .count();
    }

    List<WorkingOrder> snapshot() {
        List<WorkingOrder> result = new ArrayList<>();
        for (WorkingOrder o : byOrderId.values()) {
            if (o.status == WorkingOrder.Status.WORKING || o.status == WorkingOrder.Status.NEW) {
                result.add(o);
            }
        }
        return result;
    }
}
