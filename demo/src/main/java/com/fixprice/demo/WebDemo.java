package com.fixprice.demo;

import com.fixprice.client.SimulatedClient;
import com.fixprice.common.Instrument;
import com.fixprice.engine.EngineConfig;
import com.fixprice.engine.PricingEngine;
import com.fixprice.fix.Log;
import com.fixprice.lp.LiquidityProviderSimulator;
import com.fixprice.lp.LpProfile;
import com.fixprice.lp.MarketModel;
import com.fixprice.fix.FixMessageLog;
import com.fixprice.web.WebServer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Full lifecycle demo with a web dashboard.
 * <p>
 * Usage: WebDemo [webPort] [staticDir]
 * <p>
 * Runs until killed. Open http://localhost:8080 to view the dashboard.
 */
public final class WebDemo {
    public static void main(String[] args) throws Exception {
        FixMessageLog.enable();
        Log.enableCapture();

        int webPort = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path staticDir = args.length > 1 ? Path.of(args[1]) : null;

        MarketModel market = new MarketModel(Instrument.DEFAULTS, 0.10, 300, 42);
        LiquidityProviderSimulator lps = new LiquidityProviderSimulator(0, "ENGINE", market, LpProfile.defaults(), 100).start();
        Path dataDir = Path.of("data");
        PricingEngine engine = new PricingEngine(EngineConfig.defaults(lps.port(), 0), dataDir).start();
        FullLifecycleDemo.waitFor("LPs connected", engine::lpsConnected, 10_000);

        WebServer web = new WebServer(engine, webPort, staticDir).start();

        double[] sizes = {1_000_000, 2_000_000, 3_000_000, 5_000_000};
        List<SimulatedClient> clients = new ArrayList<>();
        long seed = 7;
        for (String id : List.of("CLIENT_A", "CLIENT_B", "CLIENT_C")) {
            clients.add(new SimulatedClient(id, "localhost", engine.clientPort(), Instrument.DEFAULTS, 250, sizes, seed++).start());
        }
        FullLifecycleDemo.waitFor("clients connected", () -> clients.stream().allMatch(SimulatedClient::isLoggedOn), 10_000);

        Log.info("demo", "running with web dashboard on port " + web.port() + " — press Ctrl+C to stop");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("demo", "shutting down...");
            clients.forEach(SimulatedClient::stopTrading);
            try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            clients.forEach(SimulatedClient::close);
            web.close();
            engine.close();
            lps.close();
        }));

        while (true) {
            Thread.sleep(5000);
            engine.report();
        }
    }
}
