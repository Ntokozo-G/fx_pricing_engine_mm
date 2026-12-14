package com.fixprice.engine;

import com.fixprice.fix.Log;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The single thread that owns all engine state: the book, client subscriptions, positions and
 * hedges. FIX callbacks only post events here. One writer means no locks in the business logic
 * and a deterministic order of events, the same design LMAX-style trading systems use.
 */
public final class EngineLoop implements AutoCloseable {
    private final ExecutorService loop = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "engine-loop");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "engine-timers");
        t.setDaemon(true);
        return t;
    });

    public void post(Runnable event) {
        loop.execute(() -> {
            try {
                event.run();
            } catch (RuntimeException e) {
                Log.warn("engine", "event failed: " + e);
                e.printStackTrace();
            }
        });
    }

    /** Run on the loop and wait for the answer (for snapshots and tests). */
    public <T> T call(Callable<T> c) {
        CompletableFuture<T> f = new CompletableFuture<>();
        post(() -> {
            try { f.complete(c.call()); } catch (Exception e) { f.completeExceptionally(e); }
        });
        return f.join();
    }

    public void every(long millis, Runnable event) {
        timers.scheduleAtFixedRate(() -> post(event), millis, millis, TimeUnit.MILLISECONDS);
    }

    @Override public void close() {
        timers.shutdownNow();
        loop.shutdownNow();
    }
}
