package com.fixprice.fix;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class SessionStore {
    private final Path dir;

    public SessionStore(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
    }

    public synchronized void save(String sessionKey, int outSeq, int inSeq) {
        try {
            Files.writeString(dir.resolve(sessionKey + ".seq"), outSeq + "\n" + inSeq + "\n");
        } catch (IOException e) {
            Log.warn("session-store", "save failed for " + sessionKey + ": " + e.getMessage());
        }
    }

    public int[] load(String sessionKey) {
        Path f = dir.resolve(sessionKey + ".seq");
        if (!Files.exists(f)) return null;
        try {
            List<String> lines = Files.readAllLines(f);
            if (lines.size() < 2) return null;
            return new int[]{ Integer.parseInt(lines.get(0).trim()), Integer.parseInt(lines.get(1).trim()) };
        } catch (IOException | NumberFormatException e) {
            Log.warn("session-store", "load failed for " + sessionKey + ": " + e.getMessage());
            return null;
        }
    }

    public static String key(String sender, String target) {
        return sender + "_" + target;
    }
}
