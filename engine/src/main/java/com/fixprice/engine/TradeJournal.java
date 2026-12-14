package com.fixprice.engine;

import com.fixprice.fix.Log;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class TradeJournal implements AutoCloseable {
    private final Path file;
    private BufferedWriter writer;

    public TradeJournal(Path file) throws IOException {
        this.file = file;
        Files.createDirectories(file.getParent());
        this.writer = Files.newBufferedWriter(file,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }

    public synchronized void record(Trade t) {
        try {
            writer.write(String.valueOf(t.time().toEpochMilli()));
            writer.write(',');
            writer.write(t.kind().name());
            writer.write(',');
            writer.write(t.counterparty());
            writer.write(',');
            writer.write(t.orderId());
            writer.write(',');
            writer.write(t.symbol());
            writer.write(',');
            writer.write(t.weBuy() ? "true" : "false");
            writer.write(',');
            writer.write(Double.toString(t.qty()));
            writer.write(',');
            writer.write(Double.toString(t.price()));
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            Log.warn("journal", "write failed: " + e.getMessage());
        }
    }

    public List<Trade> replay() {
        List<Trade> trades = new ArrayList<>();
        if (!Files.exists(file)) return trades;
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) continue;
                String[] parts = line.split(",", 8);
                if (parts.length < 8) continue;
                trades.add(new Trade(
                        Instant.ofEpochMilli(Long.parseLong(parts[0])),
                        Trade.Kind.valueOf(parts[1]),
                        parts[2],
                        parts[3],
                        parts[4],
                        Boolean.parseBoolean(parts[5]),
                        Double.parseDouble(parts[6]),
                        Double.parseDouble(parts[7])));
            }
        } catch (IOException e) {
            Log.warn("journal", "replay failed: " + e.getMessage());
        }
        return trades;
    }

    public static TradeJournal load(Path file) throws IOException {
        return new TradeJournal(file);
    }

    @Override
    public synchronized void close() {
        if (writer != null) {
            try { writer.close(); } catch (IOException ignored) {}
            writer = null;
        }
    }
}
