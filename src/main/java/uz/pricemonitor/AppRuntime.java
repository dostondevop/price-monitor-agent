package uz.pricemonitor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.notify.DigestService;
import uz.pricemonitor.store.Migrator;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.support.Maintenance;
import uz.pricemonitor.support.Workers;
import uz.pricemonitor.telegram.BotHandler;
import uz.pricemonitor.telegram.Msg;
import uz.pricemonitor.telegram.TelegramApi;
import uz.pricemonitor.telegram.TelegramPoller;
import uz.pricemonitor.tracking.TrackingScheduler;
import uz.pricemonitor.webapp.Tunnel;
import uz.pricemonitor.webapp.WebAppServer;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Starts/stops everything in order. Graceful shutdown: stop polling, finish fetches (≤10 s), close the pool. */
@Component
public class AppRuntime implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(AppRuntime.class);

    private final AppProperties props;
    private final Workers workers;
    private final TelegramPoller poller;
    private final TelegramApi tg;
    private final TrackingScheduler scheduler;
    private final DigestService digest;
    private final Maintenance maintenance;
    private final MiscRepo misc;
    private final ProductRepo products;
    private final Msg msg;
    private final WebAppServer web;
    private final Tunnel tunnel;
    private volatile boolean running;

    public AppRuntime(AppProperties props, Workers workers, TelegramPoller poller, TelegramApi tg, TrackingScheduler scheduler,
                      DigestService digest, Maintenance maintenance, MiscRepo misc, ProductRepo products, Msg msg,
                      Migrator migrator, WebAppServer web, Tunnel tunnel) {
        this.web = web;
        this.tunnel = tunnel;
        this.props = props;
        this.workers = workers;
        this.poller = poller;
        this.tg = tg;
        this.scheduler = scheduler;
        this.digest = digest;
        this.maintenance = maintenance;
        this.misc = misc;
        this.products = products;
        this.msg = msg;
    }

    @Override
    public void start() {
        if (props.getTelegram().getToken() == null || props.getTelegram().getToken().isBlank()) {
            log.error("TELEGRAM_BOT_TOKEN is missing. Put it in {}\\.env", props.getDataDir());
            running = true; // nothing else to start; no non-daemon thread → the process exits
            return;
        }
        if (props.getTelegram().allowedIds().isEmpty()) {
            log.warn("TELEGRAM_ALLOWED_USER_IDS is empty: nobody can use the bot");
        }
        try {
            tg.setMyCommands(BotHandler.commands());
        } catch (Exception e) {
            log.warn("setMyCommands failed: {}", e.getMessage());
        }
        long now = System.currentTimeMillis();
        long lastAlive = misc.setting("last_alive_at").map(Long::parseLong).orElse(0L);
        int spread = scheduler.spreadOverdue();
        if (props.isBackOnlineNotice() && lastAlive > 0 && now - lastAlive > 30 * 60_000L) {
            long mins = (now - lastAlive) / 60_000;
            String gap = (mins >= 60 ? (mins / 60) + " h " : "") + (mins % 60) + " min";
            for (Long u : props.getTelegram().allowedIds()) {
                try {
                    tg.sendMessage(u, msg.t("back_online", gap, products.countEnabled(u)));
                } catch (Exception e) {
                    log.warn("back-online notice failed: {}", e.getMessage());
                }
            }
        }
        misc.putSetting("last_alive_at", String.valueOf(now));

        workers.scheduler.scheduleWithFixedDelay(scheduler::tick, 15, TrackingScheduler.TICK_MS / 1000, TimeUnit.SECONDS);
        workers.scheduler.scheduleWithFixedDelay(() -> {
            try {
                workers.notify.execute(digest::flushAll);
            } catch (RejectedExecutionException ignored) {
                // shutting down
            }
        }, 60, 60, TimeUnit.SECONDS);
        workers.scheduler.scheduleWithFixedDelay(() -> {
            try {
                maintenance.run();
            } catch (Exception e) {
                log.warn("maintenance failed", e); // never let an exception cancel the schedule
            }
        }, 2, 5, TimeUnit.MINUTES);

        if (web.start()) tunnel.start(this::publishMiniApp);
        poller.start();
        running = true;
        log.info("Bot started · {} overdue products spread over 2 min · data dir {}", spread, props.getDataDir());
    }

    @Override
    public void stop() {
        log.info("Shutting down…");
        poller.stop();
        tunnel.stop();
        web.stop();
        workers.shutdown();
        running = false;
    }

    /** New Mini App address (the quick tunnel's changes on every start): point the menu button at it. */
    private void publishMiniApp(String url) {
        try {
            tg.setChatMenuButton(null, "📦 Products", url);
            for (Long u : props.getTelegram().allowedIds()) tg.setChatMenuButton(u, "📦 Products", url);
        } catch (Exception e) {
            log.warn("setChatMenuButton failed: {}", e.getMessage());
        }
    }

    @Override
    public boolean isRunning() { return running; }
}
