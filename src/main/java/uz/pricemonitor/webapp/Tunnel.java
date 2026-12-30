package uz.pricemonitor.webapp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Publishes the Mini App: a fixed pm.webapp-url when configured, otherwise a Cloudflare quick tunnel
 * ("cloudflared tunnel --url http://127.0.0.1:PORT"), which prints a random https://….trycloudflare.com address. That
 * address changes every time the tunnel starts, so each new one is passed to the listener (which updates the bot's
 * menu button). If cloudflared exits, it is restarted after 30 s.
 */
@Component
public class Tunnel {
    private static final Logger log = LoggerFactory.getLogger(Tunnel.class);
    private static final Pattern URL = Pattern.compile("https://(?!api\\.)[-a-z0-9]+\\.trycloudflare\\.com");
    // "api.trycloudflare.com" appears in cloudflared's error lines when the tunnel request fails: never a tunnel address.

    private final AppProperties props;
    private final WebAppUrl url;
    private volatile boolean stopping;
    private volatile Process process;

    public Tunnel(AppProperties props, WebAppUrl url) {
        this.props = props;
        this.url = url;
    }

    public void start(Consumer<String> onUrl) {
        String fixed = props.getWebappUrl();
        if (fixed != null && !fixed.isBlank()) {
            String u = fixed.trim().replaceAll("/+$", "");
            url.set(u);
            onUrl.accept(u);
            log.info("Mini App at {}", u);
            return;
        }
        if (!props.isWebappTunnel()) {
            log.info("Mini App tunnel is off and no PRICE_MONITOR_WEBAPP_URL is set: the Mini App is not published");
            return;
        }
        Path exe = findCloudflared();
        if (exe == null) {
            log.warn("cloudflared not found, so the Mini App is not published. Install it (winget install Cloudflare.cloudflared) "
                    + "or set PRICE_MONITOR_CLOUDFLARED / PRICE_MONITOR_WEBAPP_URL");
            return;
        }
        Thread t = new Thread(() -> loop(exe, onUrl), "pm-tunnel");
        t.setDaemon(true);
        t.start();
    }

    private void loop(Path exe, Consumer<String> onUrl) {
        while (!stopping) {
            try {
                ProcessBuilder pb = new ProcessBuilder(exe.toString(), "tunnel", "--no-autoupdate", "--url",
                        "http://127.0.0.1:" + props.getWebappPort()).redirectErrorStream(true);
                process = pb.start();
                log.info("cloudflared started (quick tunnel)");
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        Matcher m = URL.matcher(line);
                        if (m.find() && !m.group().equals(url.get().orElse(null))) {
                            url.set(m.group());
                            log.info("Mini App published at {}", m.group());
                            try {
                                onUrl.accept(m.group());
                            } catch (Exception e) {
                                log.warn("Mini App URL listener failed: {}", e.getMessage());
                            }
                        } else if (line.contains(" ERR ")) {
                            log.warn("cloudflared: {}", line.length() > 300 ? line.substring(0, 300) : line);
                        }
                    }
                }
                int code = process.waitFor();
                if (!stopping) log.warn("cloudflared exited with code {}; restarting in 30 s", code);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("cloudflared failed: {}; retrying in 30 s", e.getMessage());
            }
            url.set(null);
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    public void stop() {
        stopping = true;
        Process p = process;
        if (p != null) p.destroy();
    }

    Path findCloudflared() {
        List<Path> candidates = new ArrayList<>();
        String configured = props.getCloudflaredPath();
        if (configured != null && !configured.isBlank()) candidates.add(Path.of(configured.trim()));
        candidates.add(props.dataPath().resolve("app").resolve("cloudflared.exe"));
        String local = System.getenv("LOCALAPPDATA");
        if (local != null) candidates.add(Path.of(local, "Microsoft", "WinGet", "Links", "cloudflared.exe"));
        candidates.add(Path.of("C:\\Program Files (x86)\\cloudflared\\cloudflared.exe"));
        candidates.add(Path.of("C:\\Program Files\\cloudflared\\cloudflared.exe"));
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                candidates.add(Path.of(dir.trim(), "cloudflared.exe"));
                candidates.add(Path.of(dir.trim(), "cloudflared"));
            }
        }
        for (Path c : candidates) {
            try {
                if (Files.isRegularFile(c)) return c;
            } catch (Exception ignored) {
                // bad PATH entry
            }
        }
        return null;
    }
}
