package uz.pricemonitor.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.fetch.SafeFetcher;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.notify.DigestService;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.Kb;
import uz.pricemonitor.telegram.Msg;
import uz.pricemonitor.telegram.TelegramApi;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Periodic housekeeping (every 5 min on the scheduler thread, each job guarded so it runs once per day/week):
 * retention, weekly VACUUM INTO backup (keep 4), daily health message, expired conversations, optional heartbeat ping.
 */
@Component
public class Maintenance {
    private static final Logger log = LoggerFactory.getLogger(Maintenance.class);
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final AppProperties props;
    private final MiscRepo misc;
    private final ObservationRepo observations;
    private final ProductRepo products;
    private final DigestService digest;
    private final TelegramApi tg;
    private final Msg msg;
    private final SafeFetcher fetcher;
    private final JdbcTemplate jdbc;

    public Maintenance(AppProperties props, MiscRepo misc, ObservationRepo observations, ProductRepo products,
                       DigestService digest, TelegramApi tg, Msg msg, SafeFetcher fetcher, JdbcTemplate jdbc) {
        this.props = props;
        this.misc = misc;
        this.observations = observations;
        this.products = products;
        this.digest = digest;
        this.tg = tg;
        this.msg = msg;
        this.fetcher = fetcher;
        this.jdbc = jdbc;
    }

    public void run() {
        ZonedDateTime now = ZonedDateTime.now(props.zone());
        String today = now.toLocalDate().toString();
        guard("purge", () -> misc.purgeExpiredConversations(System.currentTimeMillis()));
        if (now.getHour() >= 3 && !today.equals(misc.setting("retention_day").orElse(""))) {
            misc.putSetting("retention_day", today);
            guard("retention", () -> {
                int n = observations.applyRetention(System.currentTimeMillis(), props.getRetentionFullDays(),
                        props.getRetentionDailyDays(), props.getTimezone());
                if (n > 0) log.info("retention removed {} observations", n);
                digest.cleanupCards();
            });
        }
        if (now.getDayOfWeek() == DayOfWeek.SUNDAY && now.getHour() >= 4
                && !today.equals(misc.setting("backup_day").orElse(""))) {
            misc.putSetting("backup_day", today);
            guard("backup", this::backup);
        }
        if (now.getHour() >= 10 && now.getHour() < 22) {
            for (Long owner : props.getTelegram().allowedIds()) {
                String key = "health_day:" + owner;
                if (today.equals(misc.setting(key).orElse(""))) continue;
                misc.putSetting(key, today);
                guard("health", () -> health(owner));
            }
        }
        String hc = props.getHealthcheckUrl();
        if (hc != null && !hc.isBlank()) guard("heartbeat", () -> fetcher.fetch(hc, 4096, "*/*"));
    }

    private void health(long owner) throws Exception {
        List<Product> failing = products.failingSince(owner, System.currentTimeMillis() - 86_400_000L);
        if (failing.isEmpty()) return;
        tg.sendMessage(owner, msg.t("health", failing.size()), Kb.create().cb("Show", "hs").build(), null);
    }

    /** Weekly consistent snapshot with SQLite's VACUUM INTO (safe while the bot runs); keeps the newest 4. */
    void backup() throws Exception {
        Path out = props.backupsDir().resolve("pm-" + LocalDate.now(props.zone()).format(YMD) + ".db");
        Files.deleteIfExists(out); // VACUUM INTO refuses to overwrite
        jdbc.execute("VACUUM INTO '" + out.toAbsolutePath().toString().replace("'", "''") + "'");
        log.info("backup written: {}", out.getFileName());
        try (Stream<Path> s = Files.list(props.backupsDir())) {
            List<Path> dumps = s.filter(f -> f.getFileName().toString().startsWith("pm-"))
                    .sorted(Comparator.comparing(Path::getFileName).reversed()).toList();
            for (int i = 4; i < dumps.size(); i++) Files.deleteIfExists(dumps.get(i));
        }
    }

    interface Job { void run() throws Exception; }

    private static void guard(String name, Job job) {
        try {
            job.run();
        } catch (Exception e) {
            log.warn("maintenance job {} failed", name, e);
        }
    }
}
