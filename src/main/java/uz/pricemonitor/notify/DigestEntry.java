package uz.pricemonitor.notify;

import uz.pricemonitor.model.Product;
import uz.pricemonitor.render.Fmt;

import java.math.BigDecimal;
import java.util.List;

/** All pending alerts of one product merged: earliest old price → latest new price. */
public record DigestEntry(Product product, List<Long> alertIds, BigDecimal oldPrice, BigDecimal newPrice,
                          BigDecimal low30d, Long fakeSince, boolean drop, boolean backInStock,
                          boolean newCheapest, boolean nasiyaDrop) {

    public BigDecimal dropAmount() {
        return drop && oldPrice != null && newPrice != null ? oldPrice.subtract(newPrice) : BigDecimal.ZERO;
    }

    public BigDecimal dropPercent() {
        return drop ? Fmt.pct(oldPrice, newPrice) : BigDecimal.ZERO;
    }

    public boolean lowest30() {
        return drop && low30d != null && newPrice != null && newPrice.compareTo(low30d) <= 0;
    }
}
