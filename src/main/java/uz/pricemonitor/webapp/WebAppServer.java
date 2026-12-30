package uz.pricemonitor.webapp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.model.Shops;
import uz.pricemonitor.render.ThumbnailService;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ObservationRepo.Observation;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.ProductViews;
import uz.pricemonitor.tracking.NasiyaDeal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Telegram Mini App backend: the page (resources/webapp/index.html) and a small read-only JSON API, served by the JDK's
 * built-in HTTP server on 127.0.0.1 only. Every API call must carry Telegram's signed launch data (X-Init-Data) from an
 * allowlisted user; each user only ever sees their own products.
 */
@Component
public class WebAppServer {
    private static final Logger log = LoggerFactory.getLogger(WebAppServer.class);
    private static final long DAY = 86_400_000L;
    private static final long MAX_AGE_SEC = 7 * 86_400L;

    private final AppProperties props;
    private final ProductRepo products;
    private final ObservationRepo observations;
    private final MiscRepo misc;
    private final ThumbnailService thumbs;
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private ExecutorService pool;

    public WebAppServer(AppProperties props, ProductRepo products, ObservationRepo observations, MiscRepo misc,
                        ThumbnailService thumbs) {
        this.props = props;
        this.products = products;
        this.observations = observations;
        this.misc = misc;
        this.thumbs = thumbs;
    }

    /** @return true when the server is listening */
    public boolean start() {
        if (props.getWebappPort() <= 0) return false;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), props.getWebappPort()), 16);
            pool = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "pm-web");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(pool);
            server.createContext("/", this::handle);
            server.start();
            log.info("Mini App server on http://127.0.0.1:{}", props.getWebappPort());
            return true;
        } catch (IOException e) {
            log.warn("Mini App server could not start on port {}: {}", props.getWebappPort(), e.getMessage());
            return false;
        }
    }

    public void stop() {
        if (server != null) server.stop(1);
        if (pool != null) pool.shutdownNow();
    }

    // ------------------------------------------------------------------ routing
    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String path = ex.getRequestURI().getPath();
            if (!"GET".equals(ex.getRequestMethod())) { send(ex, 405, "text/plain", "method not allowed".getBytes()); return; }
            if (path.equals("/") || path.equals("/index.html")) {
                page(ex);
                return;
            }
            if (path.startsWith("/api/img/")) {
                image(ex, path.substring("/api/img/".length()));
                return;
            }
            if (!path.startsWith("/api/")) { send(ex, 404, "text/plain", "not found".getBytes()); return; }
            Long user = authorize(ex.getRequestHeaders().getFirst("X-Init-Data"));
            if (user == null) { sendJson(ex, 401, json.createObjectNode().put("error", "Open this page from the bot in Telegram.")); return; }
            if (path.equals("/api/products")) sendJson(ex, 200, productList(user));
            else if (path.startsWith("/api/product/")) {
                long id = Long.parseLong(path.substring("/api/product/".length()));
                Optional<ObjectNode> p = productDetail(user, id);
                if (p.isPresent()) sendJson(ex, 200, p.get());
                else sendJson(ex, 404, json.createObjectNode().put("error", "not found"));
            } else send(ex, 404, "text/plain", "not found".getBytes());
        } catch (NumberFormatException e) {
            send(ex, 400, "text/plain", "bad request".getBytes());
        } catch (Exception e) {
            log.warn("Mini App request {} failed", ex.getRequestURI().getPath(), e);
            try { send(ex, 500, "text/plain", "error".getBytes()); } catch (IOException ignored) { /* client gone */ }
        }
    }

    Long authorize(String initData) {
        Long user = InitData.verify(initData, props.getTelegram().getToken(), System.currentTimeMillis() / 1000, MAX_AGE_SEC);
        if (user == null || !props.getTelegram().allowedIds().contains(user)) return null;
        return user;
    }

    private void page(HttpExchange ex) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/webapp/index.html")) {
            if (in == null) { send(ex, 404, "text/plain", "page missing".getBytes()); return; }
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            send(ex, 200, "text/html; charset=utf-8", in.readAllBytes());
        }
    }

    // ------------------------------------------------------------------ data
    private static BigDecimal dealMarkup(Product p, double maxMarkup) {
        if (p.availability == Availability.OUT_OF_STOCK || !p.enabled) return null;
        if (!Boolean.TRUE.equals(NasiyaDeal.isDeal(p.lastPrice, p.nasiya3mMonthly, p.nasiya3mTotal, maxMarkup))) return null;
        return NasiyaDeal.markupPercent(p.lastPrice, NasiyaDeal.total(p.nasiya3mMonthly, p.nasiya3mTotal));
    }

    private String imgKey(long user) {
        return InitData.imageKey(props.getTelegram().getToken(), user, System.currentTimeMillis() / DAY);
    }

    ObjectNode productList(long user) {
        ObjectNode out = json.createObjectNode();
        out.put("maxMarkup", props.getNasiyaDealMaxMarkupPercent());
        out.put("sort", misc.setting("sort:" + user).orElse("ID_DESC"));
        out.put("imgKey", imgKey(user));
        out.put("user", user);
        ArrayNode arr = out.putArray("products");
        for (Product p : products.allByOwner(user)) arr.add(productJson(p));
        return out;
    }

    private ObjectNode productJson(Product p) {
        ObjectNode o = json.createObjectNode();
        o.put("id", p.id);
        o.put("title", p.title);
        if (p.variantLabel != null) o.put("variant", p.variantLabel);
        String shop = ProductViews.shopKey(p);
        o.put("shop", shop);
        o.put("shopName", Shops.name(shop));
        o.put("url", p.normalizedUrl);
        o.put("hasImage", p.imageUrl != null && !p.imageUrl.isBlank());
        o.put("currency", p.currency);
        money(o, "price", p.lastPrice);
        money(o, "nasiya", p.nasiya3mMonthly);
        money(o, "nasiyaTotal", NasiyaDeal.total(p.nasiya3mMonthly, p.nasiya3mTotal));
        BigDecimal deal = dealMarkup(p, props.getNasiyaDealMaxMarkupPercent());
        money(o, "dealMarkup", deal);
        o.put("availability", p.availability.name());
        o.put("enabled", p.enabled);
        o.put("failing", p.failCount > 0);
        if (p.lastCheckedAt != null) o.put("checkedAt", p.lastCheckedAt);
        o.put("createdAt", p.createdAt);
        observations.firstOk(p.id)
                .filter(f -> p.currency == null || f.currency() == null || p.currency.equals(f.currency()))
                .ifPresent(f -> money(o, "addedPrice", f.amount()));
        return o;
    }

    Optional<ObjectNode> productDetail(long user, long id) {
        Optional<Product> op = products.find(id, user);
        if (op.isEmpty()) return Optional.empty();
        Product p = op.get();
        long now = System.currentTimeMillis();
        ObjectNode o = productJson(p);
        money(o, "min30", observations.minOkSince(p.id, now - 30 * DAY));
        money(o, "max30", observations.maxOkSince(p.id, now - 30 * DAY));
        money(o, "reference", p.referencePrice);
        if (p.nextCheckAt > 0 && p.enabled) o.put("nextCheckAt", p.nextCheckAt);
        // price history: one point per change (plus the latest), at most 200 points, over the last 90 days
        List<Observation> ok = observations.okSince(p.id, now - 90 * DAY);
        List<Observation> changes = new ArrayList<>();
        BigDecimal last = null;
        for (int i = 0; i < ok.size(); i++) {
            Observation x = ok.get(i);
            if (x.amount() == null) continue;
            if (last == null || x.amount().compareTo(last) != 0 || i == ok.size() - 1) changes.add(x);
            last = x.amount();
        }
        int step = Math.max(1, (int) Math.ceil(changes.size() / 200.0));
        ArrayNode hist = o.putArray("history");
        for (int i = 0; i < changes.size(); i += step) {
            hist.addArray().add(changes.get(i).observedAt()).add(changes.get(i).amount());
        }
        if (!changes.isEmpty() && (changes.size() - 1) % step != 0) {
            Observation x = changes.get(changes.size() - 1);
            hist.addArray().add(x.observedAt()).add(x.amount());
        }
        ArrayNode checks = o.putArray("checks");
        for (Observation x : observations.latest(p.id, 15)) {
            ObjectNode c = checks.addObject();
            c.put("at", x.observedAt());
            c.put("status", x.status().name());
            money(c, "amount", x.amount());
            if (x.status() != ObsStatus.OK && x.errorCode() != null) c.put("error", x.errorCode());
        }
        return Optional.of(o);
    }

    private static void money(ObjectNode o, String field, BigDecimal v) {
        if (v != null) o.put(field, v);
    }

    // ------------------------------------------------------------------ images
    /** /api/img/{id}?u={user}&k={key}: the cached product photo (PNG, ≤512 px), same cache as the cards. */
    private void image(HttpExchange ex, String idPart) throws IOException {
        Map<String, String> q = query(ex.getRequestURI());
        long id = Long.parseLong(idPart);
        long user;
        try {
            user = Long.parseLong(q.getOrDefault("u", ""));
        } catch (NumberFormatException e) {
            send(ex, 403, "text/plain", "forbidden".getBytes());
            return;
        }
        String k = q.get("k");
        long day = System.currentTimeMillis() / DAY;
        boolean ok = k != null && props.getTelegram().allowedIds().contains(user)
                && (k.equals(InitData.imageKey(props.getTelegram().getToken(), user, day))
                || k.equals(InitData.imageKey(props.getTelegram().getToken(), user, day - 1)));
        Optional<Product> p = ok ? products.find(id, user) : Optional.empty();
        if (p.isEmpty() || p.get().imageUrl == null) { send(ex, 404, "text/plain", "no image".getBytes()); return; }
        Path file = props.thumbsDir().resolve(thumbName(p.get().imageUrl));
        if (!Files.isRegularFile(file)) thumbs.get(p.get().imageUrl); // fetches and caches it
        if (!Files.isRegularFile(file)) { send(ex, 404, "text/plain", "no image".getBytes()); return; }
        ex.getResponseHeaders().set("Cache-Control", "private, max-age=86400");
        send(ex, 200, "image/png", Files.readAllBytes(file));
    }

    /** Same file name the ThumbnailService cache uses. */
    private static String thumbName(String imageUrl) {
        return ThumbnailService.cacheName(imageUrl);
    }

    private static Map<String, String> query(URI uri) {
        Map<String, String> m = new HashMap<>();
        String raw = uri.getRawQuery();
        if (raw == null) return m;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) m.put(part.substring(0, eq), java.net.URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    // ------------------------------------------------------------------ output
    private void sendJson(HttpExchange ex, int code, Object body) throws IOException {
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        send(ex, code, "application/json; charset=utf-8", json.writeValueAsBytes(body));
    }

    private static void send(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
        if (body.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(body); }
    }
}
