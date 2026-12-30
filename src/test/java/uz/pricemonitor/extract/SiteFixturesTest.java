package uz.pricemonitor.extract;

import org.junit.jupiter.api.Test;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Extraction against real pages saved during the site spike (no network). */
class SiteFixturesTest {
    private final ExtractorService ex = new ExtractorService();

    private static String fixture(String p) throws IOException {
        return Files.readString(Path.of("src/test/resources/sites", p), StandardCharsets.UTF_8);
    }

    @Test
    void uzumVariantMatchingSkuWinsAndNasiyaFound() throws Exception {
        Extraction e = ex.extract("https://uzum.uz/ru/product/kastryulya-s-kryshkoj-lamart-lt1137-86?skuId=331",
                fixture("uzum.uz/product-lamart-lt1137.html"));
        Candidate best = e.bestCash().orElseThrow();
        assertEquals(new BigDecimal("405000"), best.amount());
        assertEquals("UZS", best.currency());
        assertTrue(best.confidence() >= 0.9, "sku-matched variant should be confident");
        assertEquals(new BigDecimal("151200"), e.nasiya3mMonthly);
        assertEquals(Availability.IN_STOCK, e.availability);
        assertNotNull(e.imageUrl);
        assertTrue(e.title.contains("Lamart"));
        // the 3-month monthly payment is never a cash candidate
        assertTrue(e.cashCandidates().stream().noneMatch(c -> c.amount().compareTo(e.nasiya3mMonthly) == 0));
    }

    @Test
    void mediaparkJsonLd() throws Exception {
        Extraction e = ex.extract("https://mediapark.uz/products/view/smartfon-samsung-sm-a075f-a07-4-128-black-32917",
                fixture("mediapark.uz/product-samsung-a07.html"));
        assertEquals(new BigDecimal("2059000"), e.bestCash().orElseThrow().amount());
        assertEquals("json-ld", e.bestCash().get().method());
        assertEquals("4/128 GB · Black", e.variant);
    }

    @Test
    void asaxiyJsonLdAndOwnNasiyaNotRecommendationOnes() throws Exception {
        Extraction e = ex.extract("https://asaxiy.uz/product/noutbuk-acer-aspire-go-15",
                fixture("asaxiy.uz/product-acer-aspire-go15.html"));
        BigDecimal cash = e.bestCash().orElseThrow().amount();
        assertEquals(new BigDecimal("7479000"), cash);
        assertNotNull(e.nasiya3mMonthly);
        // recommendation blocks show "47 300 so'm x 3 oy" — must be rejected by the plausibility guard
        assertTrue(NasiyaFinder.plausibleMonthly(e.nasiya3mMonthly, cash));
    }

    @Test
    void olxServiceAdWithoutPriceYieldsNoCashCandidate() throws Exception {
        Extraction e = ex.extract("https://www.olx.uz/d/obyavlenie/kartonnye-korobki-ID4vORS.html", fixture("olx.uz/ad-korobki.html"));
        assertTrue(e.bestCash().isEmpty() || e.bestCash().get().confidence() < 0.7,
                "never invent a confident price for an ad without one");
    }

    @Test
    void texnomartSpaShellHasNoCandidates() throws Exception {
        Extraction e = ex.extract("https://texnomart.uz/", fixture("texnomart.uz/home-spa-shell.html"));
        assertTrue(e.cashCandidates().stream().noneMatch(c -> c.confidence() >= 0.7));
    }

    @Test
    void installmentNearWordsIsNeverCash() {
        String html = "<html><body><div class='price'>3 999 000 so'm</div>"
                + "<div class='installment'><span class='price-month'>1 413 000 so'm/oy</span> 3 oy</div></body></html>";
        Extraction e = ex.extract("https://example.uz/p/1", html);
        assertEquals(new BigDecimal("3999000"), e.bestCash().orElseThrow().amount());
        assertEquals(new BigDecimal("1413000"), e.nasiya3mMonthly);
        assertTrue(e.candidates.stream().filter(c -> c.amount().compareTo(new BigDecimal("1413000")) == 0)
                .allMatch(c -> c.kind() == CandidateKind.INSTALLMENT_MONTHLY));
    }

    @Test
    void nasiyaNeverDerivedFromTwelveMonths() {
        String html = "<html><body><div class='price'>12 000 000 so'm</div>"
                + "<div>Nasiya: 1 250 000 so'm/oy x 12 oy</div></body></html>";
        Extraction e = ex.extract("https://example.uz/p/2", html);
        assertNull(e.nasiya3mMonthly, "missing 3-month offer must stay empty (shown as —)");
    }

    @Test
    void uzumLinkedColourWinsEvenWhenAnotherColourHasTheSamePrice() throws Exception {
        // Real report: "Qora shisha" (skuId=10975379) and "Muz" both cost 76 440; the matched one used to be dropped.
        Extraction e = ex.extract("https://uzum.uz/uz/product/suv-idish-sport-2976151?skuId=10975379",
                fixture("uzum.uz/product-suv-idish-same-price-variants.html"));
        Candidate best = e.bestCash().orElseThrow();
        assertEquals(new BigDecimal("76440"), best.amount());
        assertTrue(best.confidence() >= 0.9, "linked variant must be confident, was " + best.confidence());
        assertTrue(e.candidates.stream().anyMatch(c -> c.kind() == CandidateKind.OLD_PRICE
                && c.amount().compareTo(new BigDecimal("79000")) == 0));
        assertEquals(new BigDecimal("28538"), e.nasiya3mMonthly);
        assertTrue(e.imageUrl.startsWith("https://images.uzum.uz/"));
    }

    @Test
    void uzumDivanMatchedVariantHasNoSellerLabel() throws Exception {
        Extraction e = ex.extract("https://uzum.uz/uz/product/teddy-karkassiz-divankrovat-2488230?skuId=11725922",
                fixture("uzum.uz/product-teddy-divan.html"));
        Candidate best = e.bestCash().orElseThrow();
        assertEquals(new BigDecimal("2285000"), best.amount());
        assertTrue(best.confidence() >= 0.9);
        assertNull(best.label());
        assertTrue(e.title.startsWith("Teddy"));
    }
}
