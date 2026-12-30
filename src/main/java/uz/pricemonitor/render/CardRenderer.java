package uz.pricemonitor.render;

import uz.pricemonitor.render.Fonts.Weight;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Java2D 2048 px cards (black theme) matching digest-card-2048-dark.png: digest, product (with 30-day sparkline)
 * and comparison. Single-threaded use only (the notify thread). Output: TYPE_INT_RGB PNG.
 */
public final class CardRenderer {

    // ---- palette (dark) ----
    static final Color OUTER = new Color(0x000000);
    static final Color CARD = new Color(0x0E0E12);
    static final Color BORDER = new Color(0x282830);
    static final Color INK = new Color(0xF5F5F7);
    static final Color MUTED = new Color(0x9CA3AF);
    static final Color DIVIDER = new Color(0x26262E);
    static final Color GREEN = new Color(0x34D399), GREEN_BG = new Color(0x062E20);
    static final Color BLUE = new Color(0x60A5FA), BLUE_BG = new Color(0x0C2446);
    static final Color AMBER = new Color(0xFBBF24), AMBER_BG = new Color(0x382806);
    static final Color VIOLET = new Color(0xC4B5FD), VIOLET_BG = new Color(0x281E48);
    static final Color RED = new Color(0xF87171), RED_BG = new Color(0x3A1010);
    static final Color TILE_LIGHT = new Color(0xF2F2F5);
    static final Color TILE_DARK = new Color(0x1C1C22);

    // ---- geometry (px at 2048 width) ----
    public static final int W = 2048;
    static final int MARGIN = 40;
    static final int PAD = 112;
    static final int XR = W - PAD;
    static final int ROW_H = 360;
    static final int TILE = 260;
    /** Products per image on every list-style card (digest, /list, comparison). */
    public static final int MAX_ROWS = 7;

    public record Header(String title, String subtitle, BigDecimal savings, String currency) {}

    public record Footer(String left, String right) {}

    // =====================================================================================================
    // Digest card
    // =====================================================================================================
    public byte[] digest(List<CardItem> items, int moreCount, Header header, Footer footer) {
        int rows = Math.min(items.size(), MAX_ROWS);
        int headerBottom = 272;
        int moreH = moreCount > 0 ? 130 : 0;
        int footerTop = headerBottom + rows * ROW_H + moreH;
        int h = footerTop + 112 + MARGIN + 18;

        BufferedImage img = new BufferedImage(W, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            hints(g);
            frame(g, h);
            drawHeader(g, header);
            hline(g, headerBottom);
            for (int i = 0; i < rows; i++) {
                int y = headerBottom + i * ROW_H;
                drawRow(g, items.get(i), y);
                if (i < rows - 1) hline(g, y + ROW_H);
            }
            if (moreCount > 0) {
                int y = headerBottom + rows * ROW_H;
                hline(g, y);
                text(g, "+" + moreCount + " more " + (moreCount == 1 ? "product" : "products") + "  ·  tap “+" + moreCount
                        + " more” below", PAD, y + 82, Fonts.get(Weight.SEMIBOLD, 40), MUTED);
            }
            hline(g, footerTop);
            drawFooter(g, footer, footerTop);
        } finally {
            g.dispose();
        }
        return png(img);
    }

    /** Nasiya deal: one product row with a green badge (e.g. "0% nasiya · 3 oy"), in the digest card style. */
    public byte[] nasiyaDeal(CardItem item, String badge, Header header, Footer footer) {
        int headerBottom = 272;
        int footerTop = headerBottom + ROW_H;
        int h = footerTop + 112 + MARGIN + 18;
        BufferedImage img = new BufferedImage(W, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            hints(g);
            frame(g, h);
            drawHeader(g, header);
            hline(g, headerBottom);
            drawRow(g, item, headerBottom, List.of(), new Chip(badge, GREEN, GREEN_BG), null);
            hline(g, footerTop);
            drawFooter(g, footer, footerTop);
        } finally {
            g.dispose();
        }
        return png(img);
    }

    private void drawHeader(Graphics2D g, Header hd) {
        int y = 96;
        // icon tile with a down arrow
        fillRound(g, PAD, y, 120, 120, 30, GREEN_BG);
        g.setColor(GREEN);
        g.setStroke(new BasicStroke(13f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        int cx = PAD + 60;
        g.drawLine(cx, y + 26, cx, y + 70);
        Path2D head = new Path2D.Float();
        head.moveTo(cx - 32, y + 62);
        head.lineTo(cx + 32, y + 62);
        head.lineTo(cx, y + 96);
        head.closePath();
        g.fill(head);

        int tx = PAD + 120 + 36;
        int pillW = 0;
        if (hd.savings() != null && hd.savings().signum() > 0) {
            String s = "You save " + Fmt.card(hd.savings()) + " " + Fmt.unit(hd.currency());
            pillW = pillRight(g, s, XR, y + 22, 80, Fonts.get(Weight.BOLD, 38), GREEN, GREEN_BG, 34);
        }
        int maxTitle = XR - pillW - 40 - tx;
        text(g, ellipsize(g, hd.title(), Fonts.get(Weight.EXTRABOLD, 64), maxTitle), tx, y + 62,
                Fonts.get(Weight.EXTRABOLD, 64), INK);
        text(g, ellipsize(g, hd.subtitle(), Fonts.get(Weight.MEDIUM, 34), XR - tx), tx, y + 112,
                Fonts.get(Weight.MEDIUM, 34), MUTED);
    }

    private void drawRow(Graphics2D g, CardItem it, int y) {
        drawRow(g, it, y, List.of(), null, null);
    }

    /** extra: chips after the shop chip. pill: right-hand pill used when the item is not a drop. idPrefix: e.g. "#3  ". */
    private void drawRow(Graphics2D g, CardItem it, int y, List<Chip> extra, Chip pill, String idPrefix) {
        photoTile(g, it.photo(), PAD, y + 50, TILE);

        // ---- right column (measured first so the middle column knows its width) ----
        Font oldF = Fonts.get(Weight.MEDIUM, 38);
        Font newF = Fonts.get(Weight.EXTRABOLD, 64);
        Font unitF = Fonts.get(Weight.SEMIBOLD, 34);
        Font pillF = Fonts.get(Weight.BOLD, 32);
        String unit = Fmt.unit(it.currency());
        String newTxt = it.newPrice() == null ? "—" : Fmt.card(it.newPrice());
        String pillTxt;
        Color pfg, pbg;
        if (it.isDrop()) {
            pillTxt = Fmt.MINUS + Fmt.card(it.dropAmount()) + "  ·  " + Fmt.dropPct(it.dropPercent());
            pfg = GREEN; pbg = GREEN_BG;
        } else if (it.backInStock()) {
            pillTxt = "Available again"; pfg = BLUE; pbg = BLUE_BG;
        } else if (it.newCheapestShop()) {
            pillTxt = "Cheapest shop now"; pfg = GREEN; pbg = GREEN_BG;
        } else if (pill != null) {
            pillTxt = pill.text(); pfg = pill.fg(); pbg = pill.bg();
        } else if (it.outOfStock()) {
            pillTxt = "Out of stock"; pfg = RED; pbg = RED_BG;
        } else {
            pillTxt = null; pfg = pbg = null;
        }
        int rightW = Math.max(width(g, newF, newTxt), width(g, unitF, unit));
        if (it.isDrop()) rightW = Math.max(rightW, width(g, oldF, Fmt.card(it.oldPrice()) + " " + unit));
        if (pillTxt != null) rightW = Math.max(rightW, width(g, pillF, pillTxt) + 2 * 26);

        if (it.isDrop()) {
            String oldTxt = Fmt.card(it.oldPrice()) + " " + unit;
            int ow = width(g, oldF, oldTxt);
            text(g, oldTxt, XR - ow, y + 92, oldF, MUTED);
            g.setColor(MUTED);
            g.setStroke(new BasicStroke(3f));
            int sy = y + 92 - Math.round(g.getFontMetrics(oldF).getAscent() * 0.34f);
            g.drawLine(XR - ow - 2, sy, XR + 2, sy);
        }
        text(g, newTxt, XR - width(g, newF, newTxt), y + 172, newF, INK);
        text(g, unit, XR - width(g, unitF, unit), y + 224, unitF, MUTED);
        if (pillTxt != null) pillRight(g, pillTxt, XR, y + 252, 60, pillF, pfg, pbg, 26);

        // ---- middle column ----
        int tx = PAD + TILE + 48;
        int maxW = XR - rightW - 56 - tx;
        Font titleF = Fonts.get(Weight.BOLD, 50);
        int idW = 0;
        if (idPrefix != null) {
            text(g, idPrefix, tx, y + 100, titleF, MUTED);
            idW = width(g, titleF, idPrefix);
        }
        text(g, ellipsize(g, it.title(), titleF, maxW - idW), tx + idW, y + 100, titleF, INK);
        Font varF = Fonts.get(Weight.MEDIUM, 34);
        if (it.variant() != null && !it.variant().isBlank()) {
            text(g, ellipsize(g, it.variant(), varF, maxW), tx, y + 152, varF, MUTED);
        }
        List<Chip> chips = new ArrayList<>();
        chips.add(new Chip(it.shop(), VIOLET, VIOLET_BG));
        chips.addAll(extra);
        if (it.newCheapestShop()) chips.add(new Chip("Cheapest now", GREEN, GREEN_BG));
        if (it.lowest30d() && it.isDrop()) chips.add(new Chip("Lowest in 30 days", GREEN, GREEN_BG));
        if (it.fakeDiscountDate() != null) chips.add(new Chip("Price was raised on " + it.fakeDiscountDate() + " before this drop", AMBER, AMBER_BG));
        if (it.backInStock()) chips.add(new Chip("Back in stock", BLUE, BLUE_BG));
        chipsRow(g, chips, tx, y + 176, maxW);

        Font nl = Fonts.get(Weight.MEDIUM, 34);
        Font nv = Fonts.get(Weight.SEMIBOLD, 34);
        String label = "Nasiya 3 oy:  ";
        text(g, label, tx, y + 292, nl, MUTED);
        String val = it.nasiyaMonthly() == null ? "—" : Fmt.card(it.nasiyaMonthly()) + " " + unit + "/oy";
        text(g, val, tx + width(g, nl, label), y + 292, nv, it.nasiyaMonthly() == null ? MUTED : INK);
    }

    private void drawFooter(Graphics2D g, Footer f, int top) {
        Font ff = Fonts.get(Weight.MEDIUM, 30);
        text(g, f.left(), PAD, top + 70, ff, MUTED);
        if (f.right() != null) text(g, f.right(), XR - width(g, ff, f.right()), top + 70, ff, MUTED);
    }

    // =====================================================================================================
    // Product card (/product): one item, 30-day sparkline, min/max
    // =====================================================================================================
    public record ProductCard(CardItem item, List<BigDecimal> series30d, List<String> seriesLabels, BigDecimal min30,
                              BigDecimal max30, BigDecimal reference, String ruleText, String availability,
                              String lastChecked, Footer footer) {}

    public byte[] product(ProductCard pc) {
        CardItem it = pc.item();
        boolean chart = pc.series30d() != null && pc.series30d().size() >= 2;
        int h = chart ? 1500 : 1160; // no history yet → compact card instead of an empty chart
        BufferedImage img = new BufferedImage(W, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            hints(g);
            frame(g, h);
            int big = 400;
            photoTile(g, it.photo(), PAD, 112, big);
            int tx = PAD + big + 64;
            int maxW = XR - tx;
            Font titleF = Fonts.get(Weight.EXTRABOLD, 60);
            List<String> lines = wrap(g, it.title(), titleF, maxW, 2);
            int ty = 112 + 64;
            for (String l : lines) { text(g, l, tx, ty, titleF, INK); ty += 74; }
            if (it.variant() != null) { text(g, it.variant(), tx, ty, Fonts.get(Weight.MEDIUM, 36), MUTED); ty += 24; }
            List<Chip> chips = new ArrayList<>();
            chips.add(new Chip(it.shop(), VIOLET, VIOLET_BG));
            if ("IN_STOCK".equals(pc.availability())) chips.add(new Chip("In stock", BLUE, BLUE_BG));
            else if ("OUT_OF_STOCK".equals(pc.availability())) chips.add(new Chip("Out of stock", RED, RED_BG));
            if (it.lowest30d()) chips.add(new Chip("Lowest in 30 days", GREEN, GREEN_BG));
            chips.add(new Chip(pc.ruleText(), AMBER, AMBER_BG));
            chipsRow(g, chips, tx, ty + 14, maxW);
            // price sits under the chips (long two-line titles push it down) and never above the photo bottom
            int py = Math.max(112 + big - 36, ty + 14 + 54 + 118);

            String unit = Fmt.unit(it.currency());
            Font pf = Fonts.get(Weight.EXTRABOLD, 104);
            String priceTxt = it.newPrice() == null ? "—" : Fmt.card(it.newPrice());
            text(g, priceTxt, tx, py, pf, INK);
            Font uf = Fonts.get(Weight.SEMIBOLD, 44);
            text(g, unit, tx + width(g, pf, priceTxt) + 20, py, uf, MUTED);
            if (it.isDrop()) {
                // Shop's crossed-out price and the discount, like the shop shows it.
                int ox = tx + width(g, pf, priceTxt) + 20 + width(g, uf, unit) + 48;
                Font of = Fonts.get(Weight.MEDIUM, 48);
                String oldTxt = Fmt.card(it.oldPrice());
                int oy = py - 4;
                text(g, oldTxt, ox, oy, of, MUTED);
                g.setColor(MUTED);
                g.setStroke(new BasicStroke(4f));
                int ow = width(g, of, oldTxt);
                g.drawLine(ox - 4, oy - 17, ox + ow + 4, oy - 17);
                int pct = it.oldPrice().subtract(it.newPrice()).multiply(BigDecimal.valueOf(100))
                        .divide(it.oldPrice(), 0, java.math.RoundingMode.HALF_UP).intValue();
                if (pct > 0) chipsRow(g, List.of(new Chip("−" + pct + "%", GREEN, GREEN_BG)), ox + ow + 28, oy - 56, XR - ox - ow - 28);
            }

            int y = Math.max(112 + big + 56, py + 60);
            hline(g, y);
            // stats row
            String[][] stats = {
                    {"Nasiya 3 oy", it.nasiyaMonthly() == null ? "—" : Fmt.card(it.nasiyaMonthly()) + " " + unit + "/oy"},
                    {"Reference", pc.reference() == null ? "—" : Fmt.card(pc.reference())},
                    {"Lowest 30 d", pc.min30() == null ? "—" : Fmt.card(pc.min30())},
                    {"Highest 30 d", pc.max30() == null ? "—" : Fmt.card(pc.max30())}};
            int colW = (XR - PAD) / stats.length;
            for (int i = 0; i < stats.length; i++) {
                int x = PAD + i * colW;
                text(g, stats[i][0], x, y + 72, Fonts.get(Weight.MEDIUM, 32), MUTED);
                text(g, ellipsize(g, stats[i][1], Fonts.get(Weight.BOLD, 46), colW - 24), x, y + 136, Fonts.get(Weight.BOLD, 46), INK);
            }
            y += 186;
            hline(g, y);
            if (chart) {
                text(g, "Price · last 30 days", PAD, y + 76, Fonts.get(Weight.SEMIBOLD, 38), INK);
                sparkline(g, pc.series30d(), pc.seriesLabels(), PAD, y + 120, XR - PAD, 380, unit);
            } else {
                text(g, "Price history appears here after a few checks", PAD, y + 90, Fonts.get(Weight.MEDIUM, 36), MUTED);
            }
            int fy = h - MARGIN - 130;
            hline(g, fy);
            drawFooter(g, pc.footer(), fy);
        } finally {
            g.dispose();
        }
        return png(img);
    }

    private void sparkline(Graphics2D g, List<BigDecimal> s, List<String> labels, int x, int y, int w, int h, String unit) {
        if (s == null || s.size() < 2) {
            text(g, "Not enough history yet", x, y + h / 2, Fonts.get(Weight.MEDIUM, 36), MUTED);
            return;
        }
        BigDecimal min = s.stream().min(BigDecimal::compareTo).orElseThrow();
        BigDecimal max = s.stream().max(BigDecimal::compareTo).orElseThrow();
        double lo = min.doubleValue(), hi = max.doubleValue();
        if (hi - lo < 1e-9) { hi = lo + 1; }
        int labelW = 260;
        int cw = w - labelW;
        int n = s.size();
        Path2D line = new Path2D.Double();
        Path2D area = new Path2D.Double();
        for (int i = 0; i < n; i++) {
            double px = x + (double) i / (n - 1) * cw;
            double py = y + 20 + (1 - (s.get(i).doubleValue() - lo) / (hi - lo)) * (h - 80);
            if (i == 0) { line.moveTo(px, py); area.moveTo(px, y + h - 60); area.lineTo(px, py); }
            else { line.lineTo(px, py); area.lineTo(px, py); }
        }
        area.lineTo(x + cw, y + h - 60);
        area.closePath();
        g.setPaint(new GradientPaint(0, y, new Color(52, 211, 153, 70), 0, y + h, new Color(52, 211, 153, 0)));
        g.fill(area);
        g.setColor(DIVIDER);
        g.setStroke(new BasicStroke(2f));
        g.drawLine(x, y + h - 60, x + cw, y + h - 60);
        g.setColor(GREEN);
        g.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(line);
        double lx = x + cw, ly = y + 20 + (1 - (s.get(n - 1).doubleValue() - lo) / (hi - lo)) * (h - 80);
        g.fill(new Ellipse2D.Double(lx - 12, ly - 12, 24, 24));
        Font lf = Fonts.get(Weight.SEMIBOLD, 32);
        text(g, Fmt.card(max), x + cw + 28, y + 44, lf, MUTED);
        text(g, Fmt.card(min), x + cw + 28, y + h - 70, lf, MUTED);
        if (labels != null && labels.size() == n) {
            Font df = Fonts.get(Weight.MEDIUM, 28);
            text(g, labels.get(0), x, y + h - 14, df, MUTED);
            String last = labels.get(n - 1);
            text(g, last, x + cw - width(g, df, last), y + h - 14, df, MUTED);
        }
    }

    // =====================================================================================================
    // Comparison card (/compare): one product across shops
    // =====================================================================================================
    public record CompareRow(CardItem item, boolean cheapest, boolean cheapestNasiya, String lastChecked) {}

    public byte[] comparison(String title, String subtitle, List<CompareRow> rows, Footer footer) {
        int headerBottom = 272;
        int n = Math.min(rows.size(), MAX_ROWS);
        int footerTop = headerBottom + n * ROW_H;
        int h = footerTop + 112 + MARGIN + 18;
        BufferedImage img = new BufferedImage(W, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            hints(g);
            frame(g, h);
            fillRound(g, PAD, 96, 120, 120, 30, VIOLET_BG);
            g.setColor(VIOLET);
            g.setStroke(new BasicStroke(12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < 3; i++) g.drawLine(PAD + 30, 96 + 34 + i * 26, PAD + 30 + 60 - i * 16, 96 + 34 + i * 26);
            int tx = PAD + 156;
            text(g, ellipsize(g, title, Fonts.get(Weight.EXTRABOLD, 64), XR - tx), tx, 158, Fonts.get(Weight.EXTRABOLD, 64), INK);
            text(g, subtitle, tx, 208, Fonts.get(Weight.MEDIUM, 34), MUTED);
            hline(g, headerBottom);
            for (int i = 0; i < n; i++) {
                CompareRow r = rows.get(i);
                CardItem it = r.item();
                List<Chip> more = new ArrayList<>();
                if (r.cheapest()) more.add(new Chip("Cheapest", GREEN, GREEN_BG));
                if (r.cheapestNasiya()) more.add(new Chip("Cheapest nasiya", GREEN, GREEN_BG));
                ListStatus st = it.outOfStock() ? ListStatus.OUT_OF_STOCK : ListStatus.TRACKING;
                listRow(g, new ListRow(it, st, r.lastChecked()), headerBottom + i * ROW_H, more);
                if (i < n - 1) hline(g, headerBottom + (i + 1) * ROW_H);
            }
            hline(g, footerTop);
            drawFooter(g, footer, footerTop);
        } finally {
            g.dispose();
        }
        return png(img);
    }

    // =====================================================================================================
    // Product list (/list): the same full rows as the digest card, up to LIST_MAX per image
    // =====================================================================================================
    public enum ListStatus { TRACKING, PAUSED, FAILING, OUT_OF_STOCK }

    /** item.oldPrice() = the price when tracking started (null if unknown); the row shows the change since then. */
    public record ListRow(CardItem item, ListStatus status, String lastChecked) {}

    public static final int LIST_MAX = MAX_ROWS;

    public static final int LIST_HEADER_BOTTOM = 272;

    public byte[] productList(String title, String subtitle, List<ListRow> rows, Footer footer) {
        return png(productListImage(title, subtitle, rows, footer));
    }

    /** One product row's area in a list image, for clickable links in the PDF. */
    public static PdfWriter.Link listRowLink(int index, String url) {
        return new PdfWriter.Link(0, LIST_HEADER_BOTTOM + index * ROW_H, W, ROW_H, url);
    }

    public BufferedImage productListImage(String title, String subtitle, List<ListRow> rows, Footer footer) {
        int headerBottom = LIST_HEADER_BOTTOM;
        int n = Math.min(rows.size(), LIST_MAX);
        int footerTop = headerBottom + Math.max(n, 1) * ROW_H;
        int h = footerTop + 112 + MARGIN + 18;
        BufferedImage img = new BufferedImage(W, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            hints(g);
            frame(g, h);
            // header: blue tile with a 2x2 grid icon
            fillRound(g, PAD, 96, 120, 120, 30, BLUE_BG);
            for (int i = 0; i < 4; i++) {
                fillRound(g, PAD + 28 + (i % 2) * 36, 96 + 28 + (i / 2) * 36, 28, 28, 10, BLUE);
            }
            int tx = PAD + 156;
            text(g, ellipsize(g, title, Fonts.get(Weight.EXTRABOLD, 64), XR - tx), tx, 158, Fonts.get(Weight.EXTRABOLD, 64), INK);
            text(g, ellipsize(g, subtitle, Fonts.get(Weight.MEDIUM, 34), XR - tx), tx, 208, Fonts.get(Weight.MEDIUM, 34), MUTED);
            hline(g, headerBottom);
            for (int i = 0; i < n; i++) {
                listRow(g, rows.get(i), headerBottom + i * ROW_H, List.of());
                if (i < n - 1) hline(g, headerBottom + (i + 1) * ROW_H);
            }
            hline(g, footerTop);
            drawFooter(g, footer, footerTop);
        } finally {
            g.dispose();
        }
        return img;
    }

    private void listRow(Graphics2D g, ListRow r, int y, List<Chip> more) {
        CardItem it = r.item();
        String variant = it.variant() == null || it.variant().isBlank() ? null : it.variant();
        if (r.lastChecked() != null) variant = (variant == null ? "" : variant + "  ·  ") + "checked " + r.lastChecked();
        // lowest-30-days goes in as an extra chip (drawRow only shows it on drops)
        CardItem shown = new CardItem(it.productId(), it.title(), variant, it.shop(), it.url(), it.photo(), it.oldPrice(),
                it.newPrice(), it.currency(), it.nasiyaMonthly(), false, null, false, false, false); // stock shown as a chip
        List<Chip> extra = new ArrayList<>(more);
        switch (r.status()) {
            case PAUSED -> extra.add(new Chip("Paused", AMBER, AMBER_BG));
            case FAILING -> extra.add(new Chip("Check failing", RED, RED_BG));
            case OUT_OF_STOCK -> extra.add(new Chip("Out of stock", RED, RED_BG));
            default -> { }
        }
        if (it.lowest30d()) extra.add(new Chip("Lowest in 30 days", GREEN, GREEN_BG));
        Chip pill = null;
        if (it.oldPrice() != null && it.newPrice() != null && !shown.isDrop()) {
            int cmp = it.newPrice().compareTo(it.oldPrice());
            if (cmp > 0) {
                BigDecimal up = it.newPrice().subtract(it.oldPrice());
                BigDecimal pct = up.multiply(BigDecimal.valueOf(100)).divide(it.oldPrice(), 1, java.math.RoundingMode.HALF_UP);
                pill = new Chip("+" + Fmt.card(up) + "  ·  +" + pct.toPlainString() + "%", AMBER, AMBER_BG);
            } else {
                pill = new Chip("Same as when added", MUTED, DIVIDER);
            }
        } else if (r.status() == ListStatus.TRACKING && it.oldPrice() == null) {
            pill = new Chip("Tracking", GREEN, GREEN_BG);
        }
        drawRow(g, shown, y, extra, pill, "#" + it.productId() + "  ");
    }

    // =====================================================================================================
    // primitives
    // =====================================================================================================
    record Chip(String text, Color fg, Color bg) {}

    private void chipsRow(Graphics2D g, List<Chip> chips, int x, int top, int maxW) {
        Font f = Fonts.get(Weight.SEMIBOLD, 30);
        int h = 54, padX = 22, gap = 12;
        int cx = x;
        for (Chip c : chips) {
            if (c.text() == null || c.text().isBlank()) continue;
            int remaining = x + maxW - cx;
            if (remaining < 120) break;
            String t = ellipsize(g, c.text(), f, remaining - 2 * padX);
            int w = width(g, f, t) + 2 * padX;
            fillRound(g, cx, top, w, h, h, c.bg());
            FontMetrics fm = g.getFontMetrics(f);
            text(g, t, cx + padX, top + (h + fm.getAscent() - fm.getDescent()) / 2, f, c.fg());
            cx += w + gap;
        }
    }

    /** Draws a pill whose right edge is at xRight; returns its width. */
    private int pillRight(Graphics2D g, String t, int xRight, int top, int h, Font f, Color fg, Color bg, int padX) {
        int w = width(g, f, t) + 2 * padX;
        fillRound(g, xRight - w, top, w, h, h, bg);
        FontMetrics fm = g.getFontMetrics(f);
        text(g, t, xRight - w + padX, top + (h + fm.getAscent() - fm.getDescent()) / 2, f, fg);
        return w;
    }

    /** Product photo in a rounded tile: fit-to-contain, 18 px inner margin, never cropped or stretched. */
    private void photoTile(Graphics2D g, BufferedImage photo, int x, int y, int size) {
        int radius = Math.round(size * 36f / 260f);
        boolean dark = photo != null && Thumbs.prefersDarkTile(photo);
        fillRound(g, x, y, size, size, radius * 2, dark ? TILE_DARK : TILE_LIGHT);
        Shape oldClip = g.getClip();
        g.setClip(new RoundRectangle2D.Float(x, y, size, size, radius * 2, radius * 2));
        int inner = size - 2 * Math.round(size * 18f / 260f);
        if (photo != null) {
            BufferedImage scaled = Thumbs.fit(photo, inner, inner);
            int dx = x + (size - scaled.getWidth()) / 2;
            int dy = y + (size - scaled.getHeight()) / 2;
            g.drawImage(scaled, dx, dy, null);
        } else {
            placeholder(g, x, y, size);
        }
        g.setClip(oldClip);
    }

    /** Neutral shopping-bag icon used when a photo is missing or failed to load. */
    private void placeholder(Graphics2D g, int x, int y, int size) {
        float s = size / 260f;
        Color c = new Color(0xB8BCC6);
        g.setColor(c);
        g.setStroke(new BasicStroke(10f * s, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        RoundRectangle2D bag = new RoundRectangle2D.Float(x + 70 * s, y + 92 * s, 120 * s, 110 * s, 24 * s, 24 * s);
        g.draw(bag);
        Path2D handle = new Path2D.Float();
        handle.moveTo(x + 100 * s, y + 104 * s);
        handle.curveTo(x + 100 * s, y + 50 * s, x + 160 * s, y + 50 * s, x + 160 * s, y + 104 * s);
        g.draw(handle);
    }

    private static void frame(Graphics2D g, int h) {
        g.setColor(OUTER);
        g.fillRect(0, 0, W, h);
        RoundRectangle2D card = new RoundRectangle2D.Float(MARGIN, MARGIN, W - 2 * MARGIN, h - 2 * MARGIN, 96, 96);
        g.setColor(CARD);
        g.fill(card);
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(2f));
        g.draw(new RoundRectangle2D.Float(MARGIN + 1, MARGIN + 1, W - 2 * MARGIN - 2, h - 2 * MARGIN - 2, 96, 96));
    }

    private static void hline(Graphics2D g, int y) {
        g.setColor(DIVIDER);
        g.fillRect(PAD, y - 1, XR - PAD, 2);
    }

    private static void fillRound(Graphics2D g, int x, int y, int w, int h, int arc, Color c) {
        g.setColor(c);
        g.fill(new Area(new RoundRectangle2D.Float(x, y, w, h, arc, arc)));
    }

    private static void text(Graphics2D g, String s, int x, int baseline, Font f, Color c) {
        if (s == null) return;
        g.setFont(f);
        g.setColor(c);
        g.drawString(s, x, baseline);
    }

    static int width(Graphics2D g, Font f, String s) {
        return s == null ? 0 : (int) Math.ceil(f.getStringBounds(s, g.getFontRenderContext()).getWidth());
    }

    static String ellipsize(Graphics2D g, String s, Font f, int maxW) {
        if (s == null) return "";
        if (width(g, f, s) <= maxW) return s;
        String e = "…";
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (width(g, f, s.substring(0, mid).stripTrailing() + e) <= maxW) lo = mid; else hi = mid - 1;
        }
        return s.substring(0, lo).stripTrailing() + e;
    }

    static List<String> wrap(Graphics2D g, String s, Font f, int maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String[] words = s.split("\\s+");
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String cand = line.length() == 0 ? words[i] : line + " " + words[i];
            if (width(g, f, cand) <= maxW) { line = new StringBuilder(cand); continue; }
            if (line.length() > 0) out.add(line.toString());
            line = new StringBuilder(words[i]);
            if (out.size() == maxLines - 1) {
                StringBuilder rest = new StringBuilder(line);
                for (int j = i + 1; j < words.length; j++) rest.append(' ').append(words[j]);
                out.add(ellipsize(g, rest.toString(), f, maxW));
                return out;
            }
        }
        if (line.length() > 0) out.add(ellipsize(g, line.toString(), f, maxW));
        return out;
    }

    static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_COLOR_RENDERING, RenderingHints.VALUE_COLOR_RENDER_QUALITY);
    }

    private static byte[] png(BufferedImage img) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512 * 1024);
        try {
            ImageIO.write(img, "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            img.flush();
        }
        return out.toByteArray();
    }
}
