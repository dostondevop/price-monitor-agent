package uz.pricemonitor.render;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders sample cards to ./preview/ without a database or Telegram, for checking the design in IntelliJ.
 * Usage: run main; optional args are up to 4 local image files used as product photos.
 */
public final class CardPreview {
    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        BufferedImage[] photos = new BufferedImage[4];
        List<Path> sources = new ArrayList<>();
        for (String a : args) sources.add(Path.of(a));
        if (sources.isEmpty()) {
            // no arguments: borrow real product photos the bot has already cached
            String local = System.getenv("LOCALAPPDATA");
            Path thumbs = local == null ? null : Path.of(local, "PriceMonitor", "data", "thumbs");
            if (thumbs != null && Files.isDirectory(thumbs)) {
                try (var s = Files.list(thumbs)) {
                    s.filter(p -> p.toString().endsWith(".png")).sorted().limit(4).forEach(sources::add);
                }
            }
        }
        for (int i = 0; i < Math.min(4, sources.size()); i++) {
            byte[] data = Files.readAllBytes(sources.get(i));
            photos[i] = Thumbs.fit(Thumbs.decode(data, 512), 512, 512);
        }
        List<CardItem> items = new ArrayList<>();
        items.add(new CardItem(1, "Samsung Galaxy A55 5G", "8/256 GB · Navy", "Uzum Market", "https://uzum.uz", photos[0],
                bd(4_299_000), bd(3_999_000), "UZS", bd(1_413_000), true, null, false, false, false));
        items.add(new CardItem(2, "Apple AirPods Pro 2", "USB-C", "Texnomart", "https://texnomart.uz", photos[1],
                bd(3_150_000), bd(2_849_000), "UZS", bd(1_006_000), false, null, false, false, false));
        items.add(new CardItem(3, "Artel Washing Machine 7 kg", "WF70 · White", "Mediapark", "https://mediapark.uz", photos[2],
                bd(3_890_000), bd(3_490_000), "UZS", bd(1_234_000), false, "28 Nov", false, false, false));
        items.add(new CardItem(4, "Lenovo IdeaPad Slim 3 15\"", "Ryzen 5 · 16/512 GB", "Asaxiy", "https://asaxiy.uz", photos[3],
                null, bd(7_290_000), "UZS", null, false, null, true, false, false));

        CardRenderer r = new CardRenderer();
        long t0 = System.nanoTime();
        byte[] png = r.digest(items, 0,
                new CardRenderer.Header("3 products got cheaper", "+ 1 back in stock  ·  Today, 14:35  ·  Asia/Tashkent",
                        bd(1_001_000), "UZS"),
                new CardRenderer.Footer("Price Monitor  ·  tracking 27 products  ·  next check 14:40",
                        "Tap a product in the caption to open it"));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        File outDir = new File("preview");
        outDir.mkdirs();
        Files.write(new File(outDir, "digest-card.png").toPath(), png);

        List<BigDecimal> series = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        long[] prices = {4_299_000, 4_299_000, 4_399_000, 4_399_000, 4_299_000, 4_249_000, 4_249_000, 4_199_000, 4_199_000,
                4_299_000, 4_299_000, 4_199_000, 4_099_000, 4_099_000, 3_999_000};
        for (int i = 0; i < prices.length; i++) { series.add(bd(prices[i])); labels.add((i * 2 + 4) + " Nov"); }
        labels.set(labels.size() - 1, "Today");
        byte[] prod = r.product(new CardRenderer.ProductCard(items.get(0), series, labels, bd(3_999_000), bd(4_399_000),
                bd(3_999_000), "Any drop", "IN_STOCK", "14:35",
                new CardRenderer.Footer("Price Monitor  ·  #1  ·  checked 14:35", "next check 14:40")));
        Files.write(new File(outDir, "product-card.png").toPath(), prod);

        List<CardRenderer.CompareRow> rows = List.of(
                new CardRenderer.CompareRow(items.get(0), true, true, "14:35"),
                new CardRenderer.CompareRow(new CardItem(5, "Samsung Galaxy A55 5G 8/256", null, "Mediapark", "", photos[0],
                        null, bd(4_150_000), "UZS", bd(1_480_000), false, null, false, false, false), false, false, "14:31"),
                new CardRenderer.CompareRow(new CardItem(6, "Samsung Galaxy A55 5G 8/256 Navy", null, "Asaxiy", "", photos[0],
                        null, bd(4_090_000), "UZS", null, false, null, false, false, true), false, false, "14:20"));
        byte[] cmp = r.comparison("Samsung Galaxy A55 5G 8/256", "3 shops  ·  cheapest: Uzum Market  ·  Today, 14:35", rows,
                new CardRenderer.Footer("Price Monitor  ·  group #1", "Unavailable listings never count as cheapest"));
        Files.write(new File(outDir, "compare-card.png").toPath(), cmp);

        List<CardRenderer.ListRow> list = List.of(
                new CardRenderer.ListRow(items.get(0), CardRenderer.ListStatus.TRACKING, "14:35"),
                new CardRenderer.ListRow(new CardItem(2, "Apple AirPods Pro 2", "USB-C", "Texnomart", "", photos[1],
                        bd(2_790_000), bd(2_849_000), "UZS", bd(1_006_000), false, null, false, false, false),
                        CardRenderer.ListStatus.TRACKING, "14:31"),
                new CardRenderer.ListRow(items.get(2), CardRenderer.ListStatus.FAILING, "13:02"),
                new CardRenderer.ListRow(new CardItem(4, "Lenovo IdeaPad Slim 3 15\"", "Ryzen 5 · 16/512 GB", "Asaxiy", "", photos[3],
                        bd(7_290_000), bd(7_290_000), "UZS", null, false, null, false, false, false),
                        CardRenderer.ListStatus.PAUSED, "Yesterday"),
                new CardRenderer.ListRow(new CardItem(5, "Suv idish, sport suv idish, fitnes uchun mo'ljallangan, tasmali", "Siren rang",
                        "Uzum Market", "", photos[2], bd(79_000), bd(76_440), "UZS", bd(25_480), false, null, false, false, true),
                        CardRenderer.ListStatus.OUT_OF_STOCK, "14:20"),
                new CardRenderer.ListRow(new CardItem(6, "Teddy karkassiz divan-krovat", "Pushti", "Uzum Market", "", photos[3],
                        bd(1_290_000), bd(1_190_000), "UZS", bd(396_700), true, null, false, false, false),
                        CardRenderer.ListStatus.TRACKING, "14:33"),
                new CardRenderer.ListRow(new CardItem(7, "Xiaomi Redmi Note 13 Pro", "8/256 GB · Black", "Mediapark", "", null,
                        null, bd(3_650_000), "UZS", bd(1_290_000), false, null, false, false, false),
                        CardRenderer.ListStatus.TRACKING, "14:29"));
        byte[] lst = r.productList("Your products", "7 products  ·  change since added  ·  Today, 14:35", list,
                new CardRenderer.Footer("Price Monitor  ·  checked 24/7", "Tap a number below to open a product"));
        Files.write(new File(outDir, "list-card.png").toPath(), lst);

        byte[] deal = r.nasiyaDeal(new CardItem(8, "Samsung Galaxy A55 5G", "8/256 GB · Navy", "Uzum Market", "", photos[0],
                        null, bd(450_000), "UZS", bd(155_000), false, null, false, false, false), "+3.3% nasiya · 3 oy",
                new CardRenderer.Header("Good nasiya: 3 months for +3.3%", "Pay in 3 parts for only 3.3% more  ·  Today, 14:35",
                        null, "UZS"),
                new CardRenderer.Footer("Price Monitor  ·  tracking 27 products  ·  next check 14:40",
                        "Tap a product in the caption to open it"));
        Files.write(new File(outDir, "nasiya-deal-card.png").toPath(), deal);

        PdfWriter pdf = new PdfWriter("Price Monitor - your products");
        for (int pg = 0; pg < 2; pg++) {
            List<PdfWriter.Link> links = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) links.add(CardRenderer.listRowLink(i, "https://uzum.uz/product/" + (i + 1)));
            pdf.addPage(r.productListImage("Your products", "14 products  ·  page " + (pg + 1) + " of 2  ·  change since added  ·  Today, 14:35",
                    list, new CardRenderer.Footer("Price Monitor  ·  checked 24/7", "Tap a product to open it in the shop")), links);
        }
        Files.write(new File(outDir, "products.pdf").toPath(), pdf.finish());

        System.out.printf("digest %d KB in %d ms (Inter bundled: %s) -> %s%n", png.length / 1024, ms, Fonts.hasRealInter(),
                outDir.getAbsolutePath());
        ImageIO.getCacheDirectory();
    }

    private static BigDecimal bd(long v) { return BigDecimal.valueOf(v); }
}
