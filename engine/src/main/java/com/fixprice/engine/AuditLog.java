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

public final class AuditLog implements AutoCloseable {

    public record AuditEntry(Instant timestamp, String event, String client, String symbol, String details) {}

    private final Path file;
    private BufferedWriter writer;

    public AuditLog(Path file) throws IOException {
        this.file = file;
        Files.createDirectories(file.getParent());
        this.writer = Files.newBufferedWriter(file,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }

    public synchronized void log(String event, String client, String symbol, String details) {
        try {
            writer.write(Instant.now().toString());
            writer.write('|');
            writer.write(event);
            writer.write('|');
            writer.write(client != null ? client : "");
            writer.write('|');
            writer.write(symbol != null ? symbol : "");
            writer.write('|');
            writer.write(details != null ? details : "");
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            Log.warn("audit", "write failed: " + e.getMessage());
        }
    }

    public List<AuditEntry> readAll() {
        List<AuditEntry> entries = new ArrayList<>();
        if (!Files.exists(file)) return entries;
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) continue;
                String[] parts = line.split("\\|", 5);
                if (parts.length < 5) continue;
                entries.add(new AuditEntry(
                        Instant.parse(parts[0]),
                        parts[1],
                        parts[2],
                        parts[3],
                        parts[4]));
            }
        } catch (Exception e) {
            Log.warn("audit", "read failed: " + e.getMessage());
        }
        return entries;
    }

    @Override
    public synchronized void close() {
        if (writer != null) {
            try { writer.close(); } catch (IOException ignored) {}
            writer = null;
        }
    }
}
