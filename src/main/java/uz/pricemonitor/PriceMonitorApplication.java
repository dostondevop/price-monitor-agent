package uz.pricemonitor;

import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import uz.pricemonitor.store.Db;
import uz.pricemonitor.support.DataDir;
import uz.pricemonitor.support.DotEnv;
import uz.pricemonitor.support.SingleInstanceLock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PriceMonitorApplication {

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        // This PC's DNS can take 10+ s per lookup; Java would forget answers after 30 s and pay that on almost every
        // check. Keep successful lookups 6 h (shop CDN addresses are stable) and failed ones only 10 s.
        java.security.Security.setProperty("networkaddress.cache.ttl", "21600");
        java.security.Security.setProperty("networkaddress.cache.negative.ttl", "10");

        // .env in the working directory (development) and in the data directory (installed).
        DotEnv.load(Path.of(".env"));
        Path dataDir = DataDir.resolve();
        DotEnv.load(dataDir.resolve(".env"));
        DataDir.createLayout(dataDir);
        Path logDir = logDir(dataDir);

        System.setProperty("PRICE_MONITOR_DATA_DIR", dataDir.toString());
        System.setProperty("PM_LOG_DIR", logDir.toString());
        System.setProperty("spring.datasource.url", Db.url(dataDir.resolve("data").resolve("pricemonitor.db")));
        System.setProperty("spring.config.additional-location",
                "optional:file:" + dataDir.resolve("application.yml").toAbsolutePath());

        // Anything thrown on a thread nobody catches still ends up in the log (and in errors.log).
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
                LoggerFactory.getLogger(PriceMonitorApplication.class).error("Uncaught exception in thread {}", t.getName(), e));

        // Single instance: the watchdog trigger starts us every 5 minutes; a second copy exits quietly.
        if (!SingleInstanceLock.acquire(dataDir.resolve("data").resolve("app.lock"))) {
            System.out.println("Price Monitor is already running - exiting.");
            System.exit(0);
            return;
        }

        LoggerFactory.getLogger(PriceMonitorApplication.class).info("Logs: {} (problems only: {})",
                logDir.resolve("price-monitor.log"), logDir.resolve("errors.log"));
        try {
            SpringApplication app = new SpringApplication(PriceMonitorApplication.class);
            app.setRegisterShutdownHook(true);
            app.run(args);
        } catch (Throwable e) {
            LoggerFactory.getLogger(PriceMonitorApplication.class).error("Startup failed", e);
            throw e;
        }
    }

    /**
     * PRICE_MONITOR_LOG_DIR wins. Run from the project folder (IntelliJ) → <project>\logs, so every error is right
     * next to the code. Installed copy → <data dir>\logs.
     */
    static Path logDir(Path dataDir) {
        String explicit = System.getenv("PRICE_MONITOR_LOG_DIR");
        if (explicit == null || explicit.isBlank()) explicit = System.getProperty("PRICE_MONITOR_LOG_DIR");
        Path dir;
        if (explicit != null && !explicit.isBlank()) dir = Path.of(explicit);
        else if (Files.exists(Path.of("pom.xml")) && Files.isDirectory(Path.of("src", "main", "java", "uz", "pricemonitor"))) {
            dir = Path.of("logs");
        } else dir = dataDir.resolve("logs");
        dir = dir.toAbsolutePath();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            System.err.println("Cannot create log folder " + dir + ": " + e.getMessage());
        }
        return dir;
    }
}
