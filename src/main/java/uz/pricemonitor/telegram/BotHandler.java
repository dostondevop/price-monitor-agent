package uz.pricemonitor.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.compare.GroupService;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.conversation.AddFlow;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Enums.RuleMode;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.notify.DigestService;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.support.Workers;
import uz.pricemonitor.telegram.TelegramApi.TelegramException;
import uz.pricemonitor.tracking.CheckService;
import uz.pricemonitor.tracking.IntervalPolicy;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

/** Routes updates: allowlist + private chats only, commands, callbacks. Heavy work goes to the worker threads. */
@Component
public class BotHandler {
    private static final Logger log = LoggerFactory.getLogger(BotHandler.class);

    private final Set<Long> allowed;
    private final Set<Long> refused = ConcurrentHashMap.newKeySet();
    private final TelegramApi tg;
    private final Msg msg;
    private final AddFlow add;
    private final ProductViews views;
    private final ProductRepo products;
    private final ObservationRepo observations;
    private final MiscRepo misc;
    private final DigestService digest;
    private final GroupService groups;
    private final CheckService checks;
    private final IntervalPolicy interval;
    private final Workers workers;
    private final AppProperties props;

    public BotHandler(AppProperties props, TelegramApi tg, Msg msg, AddFlow add, ProductViews views, ProductRepo products,
                      ObservationRepo observations, MiscRepo misc, DigestService digest, GroupService groups,
                      CheckService checks, IntervalPolicy interval, Workers workers) {
        this.allowed = props.getTelegram().allowedIds();
        this.props = props;
        this.tg = tg;
        this.msg = msg;
        this.add = add;
        this.views = views;
        this.products = products;
        this.observations = observations;
        this.misc = misc;
        this.digest = digest;
        this.groups = groups;
        this.checks = checks;
        this.interval = interval;
        this.workers = workers;
    }

    public static List<String[]> commands() {
        return List.of(
                new String[]{"app", "Open the Price Monitor app"},
                new String[]{"products", "Your tracked products"},
                new String[]{"list", "All products in one picture"},
                new String[]{"pdf", "Download all products as PDF"},
                new String[]{"shops", "Products by shop: /shops or /shop uzum"},
                new String[]{"deals", "Products with 0% or good 3-month nasiya"},
                new String[]{"sort", "Order lists: /sort price, /sort name desc…"},
                new String[]{"add", "Add a product link"},
                new String[]{"digest", "Send pending alerts now"},
                new String[]{"status", "Bot status"},
                new String[]{"product", "Product card: /product <id>"},
                new String[]{"history", "Price history: /history <id>"},
                new String[]{"compare", "Cheapest shop: /compare <group>"},
                new String[]{"group", "Group listings: /group <id> <id>"},
                new String[]{"ungroup", "Remove from group: /ungroup <id>"},
                new String[]{"quiet", "Quiet hours: /quiet 23-08 or off"},
                new String[]{"mute", "Mute alerts: /mute <hours>"},
                new String[]{"export", "CSV of products and history"},
                new String[]{"cancel", "Cancel the current step"},
                new String[]{"help", "How it works"});
    }

    public void handle(JsonNode update) {
        try {
            if (update.has("message")) onMessage(update.get("message"));
            else if (update.has("callback_query")) onCallback(update.get("callback_query"));
        } catch (TelegramException e) {
            log.warn("telegram error while handling update {}: {}", update.path("update_id").asText(), e.getMessage());
        } catch (Exception e) {
            log.error("update handling failed for update {}", update.path("update_id").asText(), e);
        }
    }

    private boolean authorized(long userId, long chatId) {
        if (allowed.contains(userId)) return true;
        if (refused.add(userId) && misc.setting("refused:" + userId).isEmpty()) {
            misc.putSetting("refused:" + userId, String.valueOf(System.currentTimeMillis()));
            try { tg.sendMessage(chatId, msg.t("unauthorized")); } catch (TelegramException ignored) { /* ignore */ }
            log.info("refused unauthorized user {}", userId);
        }
        return false;
    }

    // =====================================================================================================
    private void onMessage(JsonNode m) throws TelegramException {
        if (!"private".equals(m.path("chat").path("type").asText())) return; // groups are ignored
        long user = m.path("from").path("id").asLong();
        if (!authorized(user, m.path("chat").path("id").asLong())) return;
        String text = m.hasNonNull("text") ? m.get("text").asText() : m.path("caption").asText("");
        if (text.isBlank()) { tg.sendMessage(user, msg.t("need_link")); return; }

        if (text.startsWith("/")) {
            String[] parts = text.trim().split("\\s+");
            String cmd = parts[0].substring(1).toLowerCase(Locale.ROOT);
            int at = cmd.indexOf('@');
            if (at >= 0) cmd = cmd.substring(0, at);
            String rest = text.trim().substring(parts[0].length()).trim();
            log.info("user {} command /{} {}", user, cmd, rest.length() > 80 ? rest.substring(0, 80) + "…" : rest);
            command(user, cmd, parts, rest);
            return;
        }
        log.info("user {} sent text ({} chars)", user, text.length());
        add.onText(user, text);
    }

    private void command(long user, String cmd, String[] a, String rest) throws TelegramException {
        switch (cmd) {
            case "start" -> tg.sendMessage(user, msg.t("start"), Kb.create().cb("📦 My products", "pl:0").build(), null);
            case "help" -> tg.sendMessage(user, msg.t("help", misc.setting("quiet:" + user).orElse(props.getQuietHours())));
            case "add" -> {
                if (rest.isBlank()) tg.sendMessage(user, msg.t("need_link"));
                else add.onText(user, rest);
            }
            case "products" -> views.list(user, 0, null);
            case "list", "pics" -> onNotify(user, () -> views.listImage(user, 0));
            case "pdf" -> onNotify(user, () -> views.listPdf(user));
            case "shops", "shop", "market", "markets" -> views.shopCommand(user, rest);
            case "deals", "deal", "nasiya" -> views.deals(user, null);
            case "sort", "order" -> views.sortCommand(user, rest);
            case "app", "webapp", "miniapp" -> views.openApp(user);
            case "product" -> {
                Long id = arg(a, 1);
                if (id == null) views.list(user, 0, null);
                else onNotify(user, () -> views.imageCard(user, id));
            }
            case "history" -> {
                Long id = arg(a, 1);
                if (id == null) tg.sendMessage(user, "Usage: /history &lt;id&gt;"); else views.history(user, id);
            }
            case "compare" -> {
                Long g = arg(a, 1);
                if (g == null) {
                    StringBuilder sb = new StringBuilder("Usage: /compare &lt;group&gt;\nYour groups:");
                    misc.groupsOf(user).forEach(x -> sb.append("\n · #").append(x[0]).append(" (").append(x[1]).append(" listings)"));
                    tg.sendMessage(user, sb.toString());
                } else onNotify(user, () -> views.compare(user, g));
            }
            case "group" -> {
                List<Long> ids = new ArrayList<>();
                for (int i = 1; i < a.length; i++) { Long v = arg(a, i); if (v != null) ids.add(v); }
                if (ids.size() < 2) { tg.sendMessage(user, "Usage: /group &lt;id&gt; &lt;id&gt; [&lt;id&gt;…]"); return; }
                try {
                    long gid = groups.group(user, ids);
                    groups.checkCheapest(gid);
                    tg.sendMessage(user, msg.t("grouped", gid));
                } catch (IllegalArgumentException e) {
                    tg.sendMessage(user, Msg.esc(e.getMessage()));
                }
            }
            case "ungroup" -> {
                Long id = arg(a, 1);
                if (id == null) { tg.sendMessage(user, "Usage: /ungroup &lt;id&gt;"); return; }
                groups.ungroup(user, id);
                tg.sendMessage(user, msg.t("ungrouped", id));
            }
            case "digest" -> onNotify(user, () -> {
                if (!digest.flush(user, true)) tg.sendMessage(user, msg.t("digest_none"));
            });
            case "quiet" -> quiet(user, rest);
            case "mute" -> {
                Long h = arg(a, 1);
                mute(user, h == null ? 24 : h);
            }
            case "status" -> views.status(user);
            case "export" -> onNotify(user, () -> views.export(user));
            case "cancel" -> {
                boolean had = misc.conversation(user, System.currentTimeMillis()).isPresent();
                misc.clearConversation(user);
                tg.sendMessage(user, msg.t(had ? "cancelled" : "nothing_to_cancel"));
            }
            default -> tg.sendMessage(user, msg.t("help", props.getQuietHours()));
        }
    }

    private void quiet(long user, String rest) throws TelegramException {
        String v = rest.trim();
        if (v.equalsIgnoreCase("off")) {
            misc.putSetting("quiet:" + user, "off");
            tg.sendMessage(user, msg.t("quiet_off"));
            return;
        }
        try {
            String[] p = v.split("-");
            String norm = p[0].trim() + "-" + p[1].trim();
            LocalTime[] w = props.quietWindow(norm);
            if (w == null) throw new IllegalArgumentException();
            String stored = w[0] + "-" + w[1];
            misc.putSetting("quiet:" + user, stored);
            tg.sendMessage(user, msg.t("quiet_set", stored));
        } catch (Exception e) {
            tg.sendMessage(user, "Usage: /quiet 23-08 or /quiet 22:30-07:30 or /quiet off");
        }
    }

    private void mute(long user, long hours) throws TelegramException {
        if (hours <= 0) {
            misc.deleteSetting("mute:" + user);
            tg.sendMessage(user, msg.t("unmuted"));
            return;
        }
        long until = System.currentTimeMillis() + Math.min(hours, 24 * 30) * 3_600_000L;
        misc.putSetting("mute:" + user, String.valueOf(until));
        tg.sendMessage(user, msg.t("muted", ZonedDateTime.ofInstant(Instant.ofEpochMilli(until), props.zone())
                .format(DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH))));
    }

    // =====================================================================================================
    private void onCallback(JsonNode cq) throws TelegramException {
        String id = cq.path("id").asText();
        long user = cq.path("from").path("id").asLong();
        JsonNode m = cq.path("message");
        long chat = m.path("chat").path("id").asLong();
        long mid = m.path("message_id").asLong();
        if (!"private".equals(m.path("chat").path("type").asText("private")) || !authorized(user, chat)) {
            tg.answerCallback(id, null);
            return;
        }
        String data = cq.path("data").asText("");
        log.info("user {} pressed button {}", user, data);
        String[] p = data.split(":");
        String toast = null;
        switch (p[0]) {
            case "a" -> toast = add.onCallback(user, chat, mid, data);
            case "br" -> add.reviewNext(user);
            case "pl" -> views.list(user, intArg(p, 1), m.has("photo") || m.has("document") ? null : mid,
                    views.resolveShop(user, strArg(p, 2)));
            case "li" -> {
                String shop = views.resolveShop(user, strArg(p, 2));
                onNotify(user, () -> views.listImage(user, intArg(p, 1), shop));
            }
            case "lp" -> {
                String shop = views.resolveShop(user, strArg(p, 1));
                onNotify(user, () -> views.listPdf(user, shop));
            }
            case "sh" -> views.shops(user, m.has("photo") || m.has("document") ? null : mid);
            case "sm" -> views.sortMenu(user, views.resolveShop(user, strArg(p, 1)), m.has("photo") || m.has("document") ? null : mid);
            case "ss" -> {
                ProductViews.Sort s = ProductViews.Sort.valueOf(p[1]);
                views.setSort(user, s);
                toast = "Sorted: " + s.shortLabel;
                views.list(user, 0, m.has("photo") || m.has("document") ? null : mid, views.resolveShop(user, strArg(p, 2)));
            }
            case "pp" -> views.card(user, longArg(p, 1), m.has("photo") || m.has("document") ? null : mid);
            case "pc" -> onNotify(user, () -> views.imageCard(user, longArg(p, 1)));
            case "ph" -> views.history(user, longArg(p, 1));
            case "pa" -> toast = togglePause(user, longArg(p, 1), m.has("photo") ? null : mid);
            case "er" -> {
                long pid = longArg(p, 1);
                tg.sendMessage(user, "⚙️ Rule for #" + pid + ":", Kb.create().row()
                        .cb("Any drop", "pr:" + pid + ":ANY_DROP").cb("Fixed amount", "pr:" + pid + ":FIXED")
                        .row().cb("Percent", "pr:" + pid + ":PERCENT").cb("Target price", "pr:" + pid + ":TARGET").build(), null);
            }
            case "pr" -> toast = setRule(user, longArg(p, 1), RuleMode.valueOf(p[2]), chat, mid);
            case "pd" -> {
                long pid = longArg(p, 1);
                Product pr = products.find(pid, user).orElse(null);
                if (pr == null) { toast = msg.t("not_found"); break; }
                tg.sendMessage(user, msg.t("confirm_delete", pid, Msg.esc(pr.title)),
                        Kb.create().cb("🗑 Yes, delete", "pdy:" + pid).cb("Keep", "pp:" + pid).build(), null);
            }
            case "pdy" -> {
                long pid = longArg(p, 1);
                products.delete(pid, user);
                misc.deleteEmptyGroups();
                tg.editMessageText(chat, mid, msg.t("deleted", pid), Kb.create().cb("📦 All products", "pl:0").build(), null);
            }
            case "fq" -> onNotify(user, () -> digest.sendFullQuality(user, longArg(p, 1)));
            case "dd" -> onNotify(user, () -> digest.sendDetails(user, longArg(p, 1)));
            case "dm" -> onNotify(user, () -> digest.sendPage(user, longArg(p, 1), intArg(p, 2)));
            case "mu" -> { mute(user, longArg(p, 1)); toast = "Muted"; }
            case "gy" -> {
                long gid = groups.group(user, List.of(longArg(p, 1), longArg(p, 2)));
                groups.checkCheapest(gid);
                tg.editMessageText(chat, mid, msg.t("grouped", gid), null, null);
            }
            case "gn" -> tg.editMessageText(chat, mid, "OK, kept separate.", null, null);
            case "sy" -> {
                boolean ok = checks.confirmSuspect(longArg(p, 1), user);
                tg.editMessageText(chat, mid, ok ? msg.t("suspect_ok") : msg.t("stale"), null, null);
            }
            case "sn" -> {
                observations.find(longArg(p, 1)).ifPresent(o -> observations.setStatus(o.id(), ObsStatus.SUSPECT));
                tg.editMessageText(chat, mid, msg.t("suspect_ignored"), null, null);
            }
            case "hs" -> views.list(user, 0, null);
            default -> toast = msg.t("stale");
        }
        tg.answerCallback(id, toast);
    }

    private String togglePause(long user, long pid, Long mid) throws TelegramException {
        Product pr = products.find(pid, user).orElse(null);
        if (pr == null) return msg.t("not_found");
        pr.enabled = !pr.enabled;
        if (pr.enabled) {
            pr.pausedReason = null;
            pr.failCount = 0;
            pr.nextCheckAt = System.currentTimeMillis() + 30_000;
        } else {
            pr.pausedReason = "by you";
        }
        products.update(pr);
        if (mid != null) views.card(user, pid, mid);
        return pr.enabled ? msg.t("resumed", pid) : msg.t("paused", pid);
    }

    private String setRule(long user, long pid, RuleMode mode, long chat, long mid) throws TelegramException {
        Product pr = products.find(pid, user).orElse(null);
        if (pr == null) return msg.t("not_found");
        if (mode == RuleMode.ANY_DROP) {
            pr.ruleMode = mode;
            pr.ruleValue = null;
            products.update(pr);
            tg.editMessageText(chat, mid, "⚙️ #" + pid + " rule: Any drop", null, null);
            return "Saved";
        }
        add.startProductRuleEdit(user, pid, mode);
        tg.editMessageText(chat, mid, msg.t(switch (mode) {
            case FIXED -> "rule_value_fixed";
            case PERCENT -> "rule_value_percent";
            default -> "rule_value_target";
        }), null, null);
        return null;
    }

    // =====================================================================================================
    interface TgTask { void run() throws TelegramException; }

    /** Rendering and long sends run on the single notify thread (never in parallel). */
    private void onNotify(long user, TgTask task) throws TelegramException {
        try {
            workers.notify.execute(() -> {
                try {
                    task.run();
                } catch (TelegramException e) {
                    log.warn("telegram error: {}", e.getMessage());
                } catch (Exception e) {
                    log.error("notify task failed", e);
                    try { tg.sendMessage(user, "❌ Something went wrong, please try again."); } catch (TelegramException ignored) { /* ignore */ }
                }
            });
        } catch (RejectedExecutionException e) {
            tg.sendMessage(user, "Shutting down, try again in a minute.");
        }
    }

    private static Long arg(String[] a, int i) {
        if (a.length <= i) return null;
        try { return Long.parseLong(a[i].replace("#", "")); } catch (NumberFormatException e) { return null; }
    }

    private static long longArg(String[] p, int i) { return p.length > i ? Long.parseLong(p[i]) : 0; }

    private static String strArg(String[] p, int i) { return p.length > i ? p[i] : null; }

    private static int intArg(String[] p, int i) { return p.length > i ? Integer.parseInt(p[i]) : 0; }

    IntervalPolicy interval() { return interval; }
}
