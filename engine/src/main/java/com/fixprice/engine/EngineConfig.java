package com.fixprice.engine;

import com.fixprice.common.Instrument;
import com.fixprice.engine.pricing.ClientTier;
import com.fixprice.engine.pricing.InventorySkewPricer;
import com.fixprice.engine.pricing.Pricer;
import com.fixprice.engine.pricing.TieredMarkupPricer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Engine settings.
 *
 * @param engineCompId  our CompID towards both LPs and clients
 * @param lpNames       LP CompIDs to connect to at lpHost:lpPort
 * @param clients       client CompIDs we accept, and their pricing tier
 * @param publishMillis how often client prices are published (conflation interval)
 * @param staleMillis   LP quotes older than this are ignored
 */
public record EngineConfig(
        String engineCompId,
        String lpHost,
        int lpPort,
        List<String> lpNames,
        int clientPort,
        Map<String, ClientTier> clients,
        Map<String, Instrument> instruments,
        RiskLimits limits,
        Pricer pricer,
        long publishMillis,
        long staleMillis) {

    public static EngineConfig defaults(int lpPort, int clientPort) {
        Map<String, ClientTier> clients = new LinkedHashMap<>();
        clients.put("CLIENT_A", ClientTier.GOLD);
        clients.put("CLIENT_B", ClientTier.SILVER);
        clients.put("CLIENT_C", ClientTier.PLATINUM);
        return new EngineConfig("ENGINE", "localhost", lpPort, List.of("LP_ALPHA", "LP_BETA", "LP_GAMMA"),
                clientPort, clients, Instrument.DEFAULTS, RiskLimits.defaults(),
                new InventorySkewPricer(new TieredMarkupPricer()), 100, 2000);
    }

    public EngineConfig withPricer(Pricer p) {
        return new EngineConfig(engineCompId, lpHost, lpPort, lpNames, clientPort, clients, instruments, limits, p,
                publishMillis, staleMillis);
    }

    public EngineConfig withLimits(RiskLimits l) {
        return new EngineConfig(engineCompId, lpHost, lpPort, lpNames, clientPort, clients, instruments, l, pricer,
                publishMillis, staleMillis);
    }
}
