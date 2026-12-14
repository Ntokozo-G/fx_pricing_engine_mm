# fx-platform

An FX pricing engine and market maker in Java 21, with simulated liquidity providers and clients, so the whole trade lifecycle runs on one machine over real FIX connections.

```
 Simulated LPs --FIX--> LP gateway --> aggregated book --> pricer --> client gateway --FIX--> simulated clients
 (3 LPs, last look)        ^                                (tier + skew)     |
                           |                                         client fills (we are principal)
                           +------------ auto-hedger <-- positions & P&L <----+
```[gradle](gradle)

No external dependencies: it builds from the JDK alone.

## Run it

```
./gradlew :demo:run --args="20"     # 20-second lifecycle demo with a summary at the end
./gradlew :demo:verify              # 48 checks: FIX protocol, pricing, P&L, reconnects, full lifecycle
```

Or run the parts as separate processes (each has a `main`):

| Process | Class | Default port |
|---|---|---|
| LP simulator | `com.fixprice.lp.LiquidityProviderSimulator [port]` | 9880 |
| Engine | `com.fixprice.engine.PricingEngine [lpPort] [clientPort]` | connects to 9880, listens on 9876 |
| Client | `com.fixprice.client.SimulatedClient CLIENT_A [host] [port]` | connects to 9876 |

Any FIX 4.4 client (QuickFIX/J, QuickFIX/n, QuickFIX/Python…) can connect to the engine as `CLIENT_A`, `CLIENT_B` or `CLIENT_C` with TargetCompID `ENGINE`.

## Modules

| Module | What it does |
|---|---|
| `fix` | FIX 4.4 tag=value codec, stream framer, session protocol (logon, heartbeats, TestRequest, sequence numbers, ResendRequest, gap fill, reconnect recovery), acceptor and initiator on virtual threads |
| `lp-sim` | Random-walk market and several LPs, each with its own spread, noise, last-look hold time and reject rate. Streams `W` snapshots, fills or rejects `D` orders with `8` execution reports |
| `engine` | LP gateway, aggregated best bid/offer, pluggable `Pricer` (tier markup + inventory skew), client gateway with conflated streaming, principal fills with our own last look and risk limits, positions and P&L (average cost), auto-hedger that routes to the best LP and retries on reject |
| `client-sim` | Clients that subscribe and trade on the prices they see |
| `demo` | One-process lifecycle demo and the `verify` checks |

## Design notes

- **One engine thread.** All engine state (book, positions, subscriptions, hedges) is owned by `EngineLoop`; FIX threads only post events. No locks in business logic, and a deterministic order of events.
- **The session layer is a pure state machine** (`Session`): no sockets or clocks inside, so every protocol rule is tested without a network.
- **Pricing is a plug-in.** Implement `com.fixprice.engine.pricing.Pricer` and pass it with `EngineConfig.withPricer(...)`.

## What's simulated

Prices are a random walk around fixed starting levels, not live rates, and time is sped up so prices move visibly. LP behaviour (spreads, reject rates, hold times) is set in `LpProfile.defaults()`.

## Not built yet

- Persistent message store and sequence numbers (in memory today, so a process restart resets them)
- TLS, admin GUI/API, audit log to disk, metrics
- RFQ, forwards and swaps, partial fills, order status requests
- High availability and failover
