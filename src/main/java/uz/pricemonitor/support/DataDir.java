package uz.pricemonitor.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Resolves %LOCALAPPDATA%\PriceMonitor (or PRICE_MONITOR_DATA_DIR) and creates its sub-folders. */
public final class DataDir {
    private DataDir() {}

    public static Path resolve() {
        String explicit = firstNonBlank(System.getProperty("PRICE_MONITOR_DATA_DIR"), System.getenv("PRICE_MONITOR_DATA_DIR"));
        if (explicit != null) return Path.of(explicit).toAbsolutePath();
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) return Path.of(local, "PriceMonitor");
        return Path.of(System.getProperty("user.home"), ".price-monitor");
    }

    public static void createLayout(Path root) {
        try {
            for (String sub : new String[]{"app", "data", "data/thumbs", "data/cards", "logs", "backups"}) {
                Files.createDirectories(root.resolve(sub));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create data directory " + root, e);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return null;
    }
}
