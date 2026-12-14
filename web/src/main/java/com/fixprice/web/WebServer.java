package com.fixprice.web;

import com.fixprice.engine.PricingEngine;
import com.fixprice.engine.RiskManager;
import com.fixprice.engine.SmartOrderRouter;
import com.fixprice.engine.Trade;
import com.fixprice.engine.WorkingOrder;
import com.fixprice.fix.FixMessageLog;
import com.fixprice.fix.Log;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public final class WebServer implements AutoCloseable {
    private final PricingEngine engine;
    private final HttpServer server;
    private final List<OutputStream> sseClients = new CopyOnWriteArrayList<>();
    private final Path staticDir;
    private volatile boolean running = true;

    public WebServer(PricingEngine engine, int port, Path staticDir) throws IOException {
        this.engine = engine;
        this.staticDir = staticDir;
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/events", this::handleSse);
        server.createContext("/api/snapshot", this::handleSnapshot);
        server.createContext("/", this::handleStatic);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    }

    public WebServer start() {
        server.start();
        Thread.ofVirtual().name("sse-pusher").start(this::ssePushLoop);
        Log.info("web", "dashboard at http://localhost:" + server.getAddress().getPort());
        return this;
    }

    public int port() { return server.getAddress().getPort(); }

    private void handleSnapshot(HttpExchange ex) throws IOException {
        if (cors(ex)) return;
        byte[] json = buildSnapshot().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, json.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(json); }
    }

    private void handleSse(HttpExchange ex) throws IOException {
        if (cors(ex)) return;
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(200, 0);
        OutputStream out = ex.getResponseBody();
        sseClients.add(out);
        try {
            while (running) Thread.sleep(1000);
        } catch (InterruptedException ignored) {
        } finally {
            sseClients.remove(out);
            try { out.close(); } catch (IOException ignored) {}
        }
    }

    private void ssePushLoop() {
        while (running) {
            try {
                Thread.sleep(500);
                String json = buildSnapshot();
                byte[] payload = ("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8);
                for (OutputStream out : sseClients) {
                    try {
                        out.write(payload);
                        out.flush();
                    } catch (IOException e) {
                        sseClients.remove(out);
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                Log.warn("web", "SSE push error: " + e.getMessage());
            }
        }
    }

    private void handleStatic(HttpExchange ex) throws IOException {
        if (cors(ex)) return;
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";

        if (staticDir != null) {
            Path file = staticDir.resolve(path.substring(1)).normalize();
            if (file.startsWith(staticDir) && Files.isRegularFile(file)) {
                byte[] data = Files.readAllBytes(file);
                ex.getResponseHeaders().set("Content-Type", mimeType(path));
                ex.sendResponseHeaders(200, data.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                return;
            }
            // SPA fallback: serve index.html for unmatched routes
            Path index = staticDir.resolve("index.html");
            if (Files.isRegularFile(index)) {
                byte[] data = Files.readAllBytes(index);
                ex.getResponseHeaders().set("Content-Type", "text/html");
                ex.sendResponseHeaders(200, data.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                return;
            }
        }
        ex.sendResponseHeaders(404, -1);
    }

    private boolean cors(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "*");
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            return true;
        }
        return false;
    }

    private String buildSnapshot() {
        PricingEngine.Snapshot snap = engine.snapshot();
        Map<String, Map<String, PricingEngine.LpQuote>> book = engine.bookSnapshot();
        Map<String, Boolean> lpStatus = engine.lpStatuses();

        StringBuilder j = new StringBuilder(8192);
        j.append('{');

        // positions
        j.append("\"positions\":{");
        boolean first = true;
        for (var e : snap.positions().entrySet()) {
            if (!first) j.append(',');
            first = false;
            var p = e.getValue();
            j.append('"').append(e.getKey()).append("\":{");
            j.append("\"symbol\":\"").append(p.symbol()).append('"');
            j.append(",\"qty\":").append(fmt(p.qty()));
            j.append(",\"avgPx\":").append(fmtPx(p.avgPx()));
            j.append(",\"mid\":").append(fmtPx(p.mid()));
            j.append(",\"realizedUsd\":").append(fmtPnl(p.realizedUsd()));
            j.append(",\"unrealizedUsd\":").append(fmtPnl(p.unrealizedUsd()));
            j.append(",\"pnlUsd\":").append(fmtPnl(p.realizedUsd() + p.unrealizedUsd()));
            j.append(",\"grossTraded\":").append(fmt(p.grossTraded()));
            j.append('}');
        }
        j.append('}');

        // stats
        j.append(",\"stats\":{");
        j.append("\"clientOrders\":").append(snap.clientOrders());
        j.append(",\"clientFills\":").append(snap.clientFills());
        j.append(",\"clientRejects\":").append(snap.clientRejects());
        j.append(",\"quotesSent\":").append(snap.quotesSent());
        j.append(",\"hedgesSent\":").append(snap.hedgesSent());
        j.append(",\"hedgesFilled\":").append(snap.hedgesFilled());
        j.append(",\"hedgesRejected\":").append(snap.hedgesRejected());
        j.append(",\"hedgesTimedOut\":").append(snap.hedgesTimedOut());
        j.append(",\"totalPnlUsd\":").append(fmtPnl(snap.totalPnlUsd()));
        j.append('}');

        // book
        j.append(",\"book\":{");
        first = true;
        for (var se : book.entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append('"').append(se.getKey()).append("\":{");
            boolean f2 = true;
            for (var le : se.getValue().entrySet()) {
                if (!f2) j.append(',');
                f2 = false;
                var q = le.getValue();
                j.append('"').append(le.getKey()).append("\":{");
                j.append("\"bid\":").append(fmtPx(q.bid()));
                j.append(",\"ask\":").append(fmtPx(q.ask()));
                j.append(",\"ageMs\":").append(q.ageMillis());
                j.append('}');
            }
            j.append('}');
        }
        j.append('}');

        // LP status
        j.append(",\"lpStatus\":{");
        first = true;
        for (var e : lpStatus.entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append('"').append(e.getKey()).append("\":").append(e.getValue());
        }
        j.append('}');

        // recent trades (last 200)
        List<Trade> blotter = snap.blotter();
        int start = Math.max(0, blotter.size() - 200);
        j.append(",\"trades\":[");
        for (int i = blotter.size() - 1; i >= start; i--) {
            if (i < blotter.size() - 1) j.append(',');
            Trade t = blotter.get(i);
            j.append("{\"time\":\"").append(t.time().toString()).append('"');
            j.append(",\"kind\":\"").append(t.kind()).append('"');
            j.append(",\"counterparty\":\"").append(t.counterparty()).append('"');
            j.append(",\"orderId\":\"").append(t.orderId()).append('"');
            j.append(",\"symbol\":\"").append(t.symbol()).append('"');
            j.append(",\"side\":\"").append(t.weBuy() ? "BUY" : "SELL").append('"');
            j.append(",\"qty\":").append(fmt(t.qty()));
            j.append(",\"price\":").append(fmtPx(t.price()));
            j.append('}');
        }
        j.append(']');

        j.append(",\"blotterSize\":").append(blotter.size());

        // FIX messages (last 100)
        List<FixMessageLog.Entry> fixMsgs = FixMessageLog.since(0, 100);
        j.append(",\"fixMessages\":[");
        for (int i = fixMsgs.size() - 1; i >= 0; i--) {
            if (i < fixMsgs.size() - 1) j.append(',');
            FixMessageLog.Entry fm = fixMsgs.get(i);
            j.append("{\"id\":").append(fm.id());
            j.append(",\"ts\":").append(fm.timestamp());
            j.append(",\"session\":\"").append(esc(fm.session())).append('"');
            j.append(",\"dir\":\"").append(fm.direction()).append('"');
            j.append(",\"msgType\":\"").append(fm.msgType()).append('"');
            j.append(",\"msgTypeName\":\"").append(fm.msgTypeName()).append('"');
            j.append(",\"sender\":\"").append(esc(fm.sender())).append('"');
            j.append(",\"target\":\"").append(esc(fm.target())).append('"');
            j.append(",\"seqNum\":").append(fm.seqNum());
            j.append(",\"summary\":\"").append(esc(fm.summary())).append('"');
            j.append(",\"raw\":\"").append(esc(fm.raw())).append('"');
            j.append('}');
        }
        j.append(']');

        // Engine logs (last 100)
        List<Log.LogEntry> logs = Log.since(0, 100);
        j.append(",\"logs\":[");
        for (int i = logs.size() - 1; i >= 0; i--) {
            if (i < logs.size() - 1) j.append(',');
            Log.LogEntry le = logs.get(i);
            j.append("{\"id\":").append(le.id());
            j.append(",\"ts\":").append(le.timestamp());
            j.append(",\"level\":\"").append(le.level()).append('"');
            j.append(",\"who\":\"").append(esc(le.who())).append('"');
            j.append(",\"msg\":\"").append(esc(le.msg())).append('"');
            j.append('}');
        }
        j.append(']');

        // LP scores from Smart Order Router
        Map<String, SmartOrderRouter.LpScore> lpScores = engine.lpScoreSnapshot();
        j.append(",\"lpScores\":{");
        first = true;
        for (var e : lpScores.entrySet()) {
            if (!first) j.append(',');
            first = false;
            SmartOrderRouter.LpScore sc = e.getValue();
            j.append('"').append(esc(e.getKey())).append("\":{");
            j.append("\"fillCount\":").append(sc.fillCount());
            j.append(",\"rejectCount\":").append(sc.rejectCount());
            j.append(",\"avgLatencyMs\":").append(String.format(java.util.Locale.US, "%.2f", sc.avgLatencyMs()));
            j.append(",\"fillRate\":").append(String.format(java.util.Locale.US, "%.4f", sc.fillRate()));
            j.append('}');
        }
        j.append('}');

        RiskManager.RiskSnapshot risk = engine.riskSnapshot();
        j.append(",\"risk\":{");
        j.append("\"circuitBreakerTripped\":").append(risk.circuitBreakerTripped());
        j.append(",\"grossNotional\":").append(fmtPnl(risk.grossNotional()));
        j.append(",\"maxGrossNotional\":").append(fmtPnl(risk.maxGrossNotional()));
        j.append(",\"dailyPnl\":").append(fmtPnl(risk.dailyPnl()));
        j.append(",\"dailyLossLimit\":").append(fmtPnl(risk.dailyLossLimit()));
        j.append(",\"positionUtilisation\":{");
        first = true;
        for (var e : risk.positionUtilisation().entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append('"').append(e.getKey()).append("\":").append(fmtPnl(e.getValue()));
        }
        j.append('}');
        j.append(",\"clientOrderRates\":{");
        first = true;
        for (var e : risk.clientOrderRates().entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append('"').append(esc(e.getKey())).append("\":").append(e.getValue());
        }
        j.append('}');
        j.append('}');

        Map<String, Double> volatility = engine.volatilitySnapshot();
        j.append(",\"volatility\":{");
        first = true;
        for (var e : volatility.entrySet()) {
            if (!first) j.append(',');
            first = false;
            j.append('"').append(e.getKey()).append("\":").append(String.format(java.util.Locale.US, "%.4f", e.getValue()));
        }
        j.append('}');

        List<WorkingOrder> workingOrders = engine.workingOrdersSnapshot();
        j.append(",\"workingOrders\":[");
        for (int i = 0; i < workingOrders.size(); i++) {
            if (i > 0) j.append(',');
            WorkingOrder wo = workingOrders.get(i);
            j.append("{\"orderId\":\"").append(esc(wo.orderId)).append('"');
            j.append(",\"clOrdId\":\"").append(esc(wo.clOrdId)).append('"');
            j.append(",\"client\":\"").append(esc(wo.client)).append('"');
            j.append(",\"symbol\":\"").append(esc(wo.symbol)).append('"');
            j.append(",\"side\":\"").append(wo.clientBuys ? "BUY" : "SELL").append('"');
            j.append(",\"qty\":").append(fmt(wo.qty));
            j.append(",\"limitPrice\":").append(Double.isNaN(wo.limitPrice) ? "0" : fmtPx(wo.limitPrice));
            j.append(",\"stopPrice\":").append(Double.isNaN(wo.stopPrice) ? "0" : fmtPx(wo.stopPrice));
            j.append(",\"type\":\"").append(wo.type.name()).append('"');
            j.append(",\"status\":\"").append(wo.status.name()).append('"');
            j.append(",\"ocoId\":").append(wo.ocoId != null ? "\"" + esc(wo.ocoId) + "\"" : "null");
            j.append('}');
        }
        j.append(']');

        j.append('}');
        return j.toString();
    }

    private static String fmt(double v) {
        if (v == 0) return "0";
        long l = (long) v;
        if (l == v) return Long.toString(l);
        return Double.toString(v);
    }

    private static String fmtPx(double v) {
        if (v == 0) return "0";
        return new java.math.BigDecimal(v).setScale(6, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString();
    }

    private static String fmtPnl(double v) {
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    private static String mimeType(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".js")) return "application/javascript";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    @Override public void close() {
        running = false;
        server.stop(1);
    }
}
