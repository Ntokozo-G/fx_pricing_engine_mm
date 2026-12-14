package com.fixprice.demo;

import com.fixprice.client.SimulatedClient;
import com.fixprice.common.Instrument;
import com.fixprice.engine.EngineConfig;
import com.fixprice.engine.PricingEngine;
import com.fixprice.engine.Trade;
import com.fixprice.fix.Log;
import com.fixprice.lp.LiquidityProviderSimulator;
import com.fixprice.lp.LpProfile;
import com.fixprice.lp.MarketModel;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The whole FX trade lifecycle in one process, over real FIX sockets on localhost:
 *
 * <ol>
 *   <li>Three simulated LPs stream prices around a random-walk market.</li>
 *   <li>The engine aggregates them, prices each client by tier plus inventory skew, and streams.</li>
 *   <li>Simulated clients trade on those prices; the engine fills them as market maker.</li>
 *   <li>Positions build up; past the threshold the hedger lays them off with the best LP.</li>
 *   <li>LPs fill or reject on last look; positions and P&L are kept throughout.</li>
 * </ol>
 *
 * Usage: FullLifecycleDemo [seconds]
 */
public final class FullLifecycleDemo {

    public record Result(PricingEngine.Snapshot engine, List<SimulatedClient> clients,
                         LiquidityProviderSimulator lps) {}

    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        Result r = run(seconds, true);
        printSummary(r);
        System.exit(0);
    }

    public static Result run(int seconds, boolean report) throws Exception {
        MarketModel market = new MarketModel(Instrument.DEFAULTS, 0.10, 300, 42);
        LiquidityProviderSimulator lps = new LiquidityProviderSimulator(0, "ENGINE", market, LpProfile.defaults(), 100).start();
        PricingEngine engine = new PricingEngine(EngineConfig.defaults(lps.port(), 0)).start();
        waitFor("LPs connected", engine::lpsConnected, 10_000);

        double[] sizes = {1_000_000, 2_000_000, 3_000_000, 5_000_000};
        List<SimulatedClient> clients = new ArrayList<>();
        long seed = 7;
        for (String id : List.of("CLIENT_A", "CLIENT_B", "CLIENT_C")) {
            clients.add(new SimulatedClient(id, "localhost", engine.clientPort(), Instrument.DEFAULTS, 250, sizes, seed++).start());
        }
        waitFor("clients connected", () -> clients.stream().allMatch(SimulatedClient::isLoggedOn), 10_000);

        long end = System.currentTimeMillis() + seconds * 1000L;
        long nextReport = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(200);
            if (report && System.currentTimeMillis() >= nextReport) {
                engine.report();
                nextReport += 5000;
            }
        }
        clients.forEach(SimulatedClient::stopTrading);
        Thread.sleep(2000); // let last fills and hedges settle
        PricingEngine.Snapshot snap = engine.snapshot();

        Result result = new Result(snap, clients, lps);
        clients.forEach(SimulatedClient::close);
        engine.close();
        lps.close();
        return result;
    }

    public static void printSummary(Result r) {
        PricingEngine.Snapshot s = r.engine();
        System.out.println();
        System.out.println("=================== FX trade lifecycle summary ===================");
        System.out.printf("Prices streamed to clients : %,d%n", s.quotesSent());
        System.out.printf("Client orders              : %,d  filled %,d  rejected %,d %s%n",
                s.clientOrders(), s.clientFills(), s.clientRejects(), s.clientRejectReasons());
        System.out.printf("Hedge orders to LPs        : %,d  filled %,d  rejected on last look %,d  timed out %,d%n",
                s.hedgesSent(), s.hedgesFilled(), s.hedgesRejected(), s.hedgesTimedOut());
        System.out.printf("LP simulator               : %,d orders, %,d filled, %,d rejected%n",
                r.lps().ordersReceived.get(), r.lps().ordersFilled.get(), r.lps().ordersRejected.get());
        System.out.println();
        System.out.println("  pair          position     avg price       mid    realized USD  unrealized USD   volume");
        for (PricingEngine.PositionView p : s.positions().values()) {
            System.out.printf("  %-8s %,13.0f %13.5f %9.5f %,15.2f %,15.2f %,10.0f%n",
                    p.symbol(), p.qty(), p.avgPx(), p.mid(), p.realizedUsd(), p.unrealizedUsd(), p.grossTraded());
        }
        System.out.printf("%n  Total P&L (USD): %,.2f%n", s.totalPnlUsd());
        System.out.println();
        System.out.println("First trades on the blotter (our side):");
        s.blotter().stream().limit(12).forEach(t -> System.out.printf("  %s  %-6s %-9s %-4s %,12.0f %-8s @ %s%n",
                t.time().toString().substring(11, 23), t.kind(), t.counterparty(),
                t.weBuy() ? "BUY" : "SELL", t.qty(), t.symbol(), Instrument.DEFAULTS.get(t.symbol()).format(t.price())));
        long hedges = s.blotter().stream().filter(t -> t.kind() == Trade.Kind.HEDGE).count();
        System.out.printf("  ... %,d trades in total (%,d client, %,d hedge)%n",
                s.blotter().size(), s.blotter().size() - hedges, hedges);
        System.out.println("===================================================================");
    }

    static void waitFor(String what, BooleanSupplier cond, long timeoutMillis) throws InterruptedException {
        long until = System.currentTimeMillis() + timeoutMillis;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > until) throw new IllegalStateException("timed out waiting for " + what);
            Thread.sleep(50);
        }
        Log.info("demo", what);
    }
}
