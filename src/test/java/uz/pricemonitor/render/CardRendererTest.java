package uz.pricemonitor.render;

import org.junit.jupiter.api.Test;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.notify.CaptionBuilder;
import uz.pricemonitor.notify.DigestEntry;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CardRendererTest {
    static { System.setProperty("java.awt.headless", "true"); }

    private static CardItem item(int i, String title) {
        return new CardItem(i, title, "8/256 GB · Navy", "Uzum Market", "https://uzum.uz/p/" + i, null,
                BigDecimal.valueOf(4_299_000), BigDecimal.valueOf(3_999_000), "UZS", null, true, null, false, false, false);
    }

    @Test
    void digestIs2048WideUnder1_5MbWithPlaceholdersAndLongTitles() throws Exception {
        List<CardItem> items = new ArrayList<>();
        items.add(item(1, "Очень длинное название товара Samsung Galaxy A55 5G 8/256 GB Navy — официальная гарантия, soʻm"));
        for (int i = 2; i <= 6; i++) items.add(item(i, "Item " + i));
        byte[] png = new CardRenderer().digest(items, 3,
                new CardRenderer.Header("6 products got cheaper", "Today, 14:35  ·  Asia/Tashkent", BigDecimal.valueOf(1_800_000), "UZS"),
                new CardRenderer.Footer("Price Monitor  ·  tracking 9 products  ·  next check 14:40", null));
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(2048, img.getWidth());
        assertTrue(img.getHeight() > 2200);
        assertTrue(png.length < 1_500_000, "PNG should stay under 1.5 MB, was " + png.length);
        assertEquals(0x000000, img.getRGB(5, 5) & 0xFFFFFF, "outer background is black");
    }

    @Test
    void numbersUseNarrowNbsp() {
        assertEquals("3 999 000", Fmt.card(BigDecimal.valueOf(3_999_000)));
        assertEquals("−7.0%", Fmt.dropPct(new BigDecimal("6.98")));
    }

    @Test
    void captionStaysUnder1024VisibleChars() {
        List<DigestEntry> es = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Product p = new Product();
            p.id = i;
            p.title = "Product with a fairly long descriptive name number " + i;
            p.domain = "uzum.uz";
            p.normalizedUrl = "https://uzum.uz/ru/product/some-long-slug-" + i + "?skuId=" + i;
            es.add(new DigestEntry(p, List.of((long) i), BigDecimal.valueOf(2_000_000), BigDecimal.valueOf(1_900_000),
                    null, null, true, false, false, false));
        }
        String html = CaptionBuilder.build(es);
        String visible = html.replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&quot;", "\"");
        assertTrue(visible.length() <= 1024, "visible length " + visible.length());
        assertTrue(html.contains("<a href=\"https://uzum.uz/ru/product/some-long-slug-0?skuId=0\">"));
        assertTrue(visible.contains("more (tap Details)"));
    }
}
