package uz.pricemonitor.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.telegram.TelegramApi.TelegramException;

/** Long polling (getUpdates?timeout=50) on one dedicated thread. Idle cost: one blocked HTTP request. */
@Component
public class TelegramPoller {
    private static final Logger log = LoggerFactory.getLogger(TelegramPoller.class);

    private final TelegramApi tg;
    private final BotHandler handler;
    private volatile boolean running;
    private Thread thread;
    private long offset;

    public TelegramPoller(TelegramApi tg, BotHandler handler) {
        this.tg = tg;
        this.handler = handler;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "pm-telegram");
        thread.setDaemon(false); // keeps the JVM alive (there is no web server)
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void loop() {
        long backoff = 1_000;
        while (running) {
            try {
                JsonNode updates = tg.getUpdates(offset, 50);
                for (JsonNode u : updates) {
                    offset = Math.max(offset, u.path("update_id").asLong() + 1);
                    handler.handle(u);
                }
                backoff = 1_000;
            } catch (TelegramException e) {
                if (!running) break;
                if (e.code == 409) {
                    log.warn("another instance is polling (409 Conflict)");
                    sleep(30_000);
                } else if (e.code == 401 || e.code == 404) {
                    log.error("Telegram rejected the bot token (HTTP {}). Fix TELEGRAM_BOT_TOKEN in .env", e.code);
                    sleep(300_000);
                } else if (e.retryAfter != null) {
                    sleep(e.retryAfter * 1000L);
                } else {
                    log.warn("polling error: {} (retry in {} s)", e.getMessage(), backoff / 1000);
                    sleep(backoff);
                    backoff = Math.min(backoff * 2, 60_000);
                }
            } catch (Exception e) {
                if (!running) break;
                log.error("polling loop error", e);
                sleep(backoff);
                backoff = Math.min(backoff * 2, 60_000);
            }
        }
        log.info("Telegram polling stopped");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
