package uz.pricemonitor.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Minimal KEY=VALUE loader. Real environment variables always win; values are never logged. */
public final class DotEnv {
    private DotEnv() {}

    public static void load(Path file) {
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String s = line.strip();
                if (s.isEmpty() || s.startsWith("#")) continue;
                if (s.startsWith("export ")) s = s.substring(7).strip();
                int eq = s.indexOf('=');
                if (eq <= 0) continue;
                String key = s.substring(0, eq).strip();
                String value = s.substring(eq + 1).strip();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                if (System.getenv(key) == null && System.getProperty(key) == null) {
                    System.setProperty(key, value);
                }
            }
        } catch (IOException e) {
            System.err.println("Cannot read " + file.getFileName() + ": " + e.getMessage());
        }
    }
}
