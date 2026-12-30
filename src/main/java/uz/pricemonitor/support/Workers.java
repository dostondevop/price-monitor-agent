package uz.pricemonitor.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The only threads in the app (besides the Telegram poller):
 * one scheduler thread, a bounded fetch pool (default 2) and one notify thread that renders cards one at a time.
 */
@Component
public class Workers {
    private static final Logger log = LoggerFactory.getLogger(Workers.class);

    public final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(named("pm-scheduler"));
    public final ThreadPoolExecutor fetch;
    public final ExecutorService notify = Executors.newSingleThreadExecutor(named("pm-notify"));

    public Workers(AppProperties props) {
        int n = Math.max(1, Math.min(4, props.getMaxConcurrentFetches()));
        this.fetch = new ThreadPoolExecutor(n, n, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), named("pm-fetch"),
                new ThreadPoolExecutor.AbortPolicy());
        this.fetch.allowCoreThreadTimeOut(true); // idle → no threads
    }

    /** Graceful: stop scheduling, give in-flight fetches up to 10 s, then let the notify thread finish. */
    public void shutdown() {
        scheduler.shutdownNow();
        fetch.shutdown();
        try {
            if (!fetch.awaitTermination(10, TimeUnit.SECONDS)) fetch.shutdownNow();
            notify.shutdown();
            if (!notify.awaitTermination(10, TimeUnit.SECONDS)) notify.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info("Workers stopped");
    }

    private static ThreadFactory named(String prefix) {
        AtomicInteger i = new AtomicInteger();
        return r -> {
            Thread t = new Thread(() -> {
                try {
                    r.run();
                } catch (Throwable e) {
                    LoggerFactory.getLogger(Workers.class).error("Uncaught in {}", Thread.currentThread().getName(), e);
                }
            }, prefix + "-" + i.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
