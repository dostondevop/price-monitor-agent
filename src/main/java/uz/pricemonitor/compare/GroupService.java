package uz.pricemonitor.compare;

import org.springframework.stereotype.Service;
import uz.pricemonitor.model.Enums.AlertType;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.store.AlertRepo;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ProductRepo;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Cross-shop grouping (v1, always user-confirmed). "Cheapest" = lowest available cash price in the same currency;
 * unavailable listings are shown but never counted. NEW_CHEAPEST_SHOP fires once per change of leader.
 */
@Service
public class GroupService {
    private final ProductRepo products;
    private final MiscRepo misc;
    private final AlertRepo alerts;

    public GroupService(ProductRepo products, MiscRepo misc, AlertRepo alerts) {
        this.products = products;
        this.misc = misc;
        this.alerts = alerts;
    }

    /** Groups the given products (all must belong to owner). Returns the group id. */
    public long group(long owner, List<Long> ids) {
        List<Product> ps = ids.stream().map(id -> products.find(id, owner).orElseThrow(
                () -> new IllegalArgumentException("#" + id + " not found"))).toList();
        Long gid = ps.stream().map(p -> p.groupId).filter(g -> g != null).findFirst().orElse(null);
        if (gid == null) gid = misc.createGroup(owner, ps.get(0).title);
        for (Product p : ps) products.setGroup(p.id, gid);
        misc.deleteEmptyGroups();
        return gid;
    }

    public void ungroup(long owner, long productId) {
        products.find(productId, owner).ifPresent(p -> products.setGroup(p.id, null));
        misc.deleteEmptyGroups();
    }

    public static Optional<Product> cheapest(List<Product> group) {
        String currency = group.stream().filter(p -> p.lastPrice != null).map(p -> p.currency)
                .findFirst().orElse("UZS");
        return group.stream()
                .filter(p -> p.enabled && p.lastPrice != null && p.availability != Availability.OUT_OF_STOCK)
                .filter(p -> currency.equals(p.currency))
                .min(Comparator.comparing(p -> p.lastPrice));
    }

    public void checkCheapest(long groupId) {
        List<Product> g = products.byGroup(groupId);
        if (g.size() < 2) return;
        Optional<Product> best = cheapest(g);
        if (best.isEmpty()) return;
        String key = "cheapest:" + groupId;
        String prev = misc.setting(key).orElse(null);
        Product b = best.get();
        if (String.valueOf(b.id).equals(prev)) return;
        misc.putSetting(key, String.valueOf(b.id));
        if (prev == null) return; // first leader: nothing changed from the user's point of view
        Product old = g.stream().filter(p -> String.valueOf(p.id).equals(prev)).findFirst().orElse(null);
        String dedup = "g" + groupId + ":" + prev + ">" + b.id + ":" + b.lastPrice.toPlainString();
        if (alerts.existsKey(dedup)) return;
        alerts.insert(b.ownerUserId, b.id, null, AlertType.NEW_CHEAPEST_SHOP, old == null ? null : old.lastPrice,
                b.lastPrice, null, null, dedup);
    }

    /** A tracked product from another shop whose title looks like the same item (token overlap ≥ 0.6). */
    public Optional<Product> similar(Product p) {
        Set<String> a = tokens(p.title);
        if (a.size() < 2) return Optional.empty();
        Product best = null;
        double bestScore = 0.6;
        for (Product o : products.allByOwner(p.ownerUserId)) {
            if (o.id == p.id || o.domain.equals(p.domain)) continue;
            if (p.groupId != null && p.groupId.equals(o.groupId)) continue;
            Set<String> b = tokens(o.title);
            Set<String> inter = new HashSet<>(a);
            inter.retainAll(b);
            Set<String> union = new HashSet<>(a);
            union.addAll(b);
            double s = union.isEmpty() ? 0 : (double) inter.size() / union.size();
            if (s >= bestScore) { bestScore = s; best = o; }
        }
        return Optional.ofNullable(best);
    }

    static Set<String> tokens(String title) {
        Set<String> out = new HashSet<>();
        if (title == null) return out;
        for (String t : title.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}/]+")) {
            if (t.length() >= 2 && !STOP.contains(t)) out.add(t);
        }
        return out;
    }

    private static final Set<String> STOP = Set.of("смартфон", "smartfon", "smartphone", "телефон", "telefon", "для",
            "uchun", "with", "and", "the", "new", "gb", "гб", "оригинал", "original");
}
