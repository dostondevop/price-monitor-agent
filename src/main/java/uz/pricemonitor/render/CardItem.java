package uz.pricemonitor.render;

import java.awt.image.BufferedImage;
import java.math.BigDecimal;

/** One product row on a card. All values are already resolved; the renderer does no I/O. */
public record CardItem(
        long productId,
        String title,
        String variant,
        String shop,
        String url,
        BufferedImage photo,          // null → placeholder icon
        BigDecimal oldPrice,          // null when not a drop
        BigDecimal newPrice,          // null when unknown
        String currency,
        BigDecimal nasiyaMonthly,     // null → "—"
        boolean lowest30d,
        String fakeDiscountDate,      // e.g. "28 Nov", null when not flagged
        boolean backInStock,
        boolean newCheapestShop,
        boolean outOfStock) {

    public boolean isDrop() {
        return oldPrice != null && newPrice != null && newPrice.compareTo(oldPrice) < 0;
    }

    public BigDecimal dropAmount() {
        return isDrop() ? oldPrice.subtract(newPrice) : BigDecimal.ZERO;
    }

    public BigDecimal dropPercent() {
        return isDrop() ? Fmt.pct(oldPrice, newPrice) : BigDecimal.ZERO;
    }
}
