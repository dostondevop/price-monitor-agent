package uz.pricemonitor.extract;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Site adapters built from the site spike (docs/site-survey.md). They run before the generic extractors and only
 * add what the generic path cannot see reliably (mostly the 3-month nasiya block). No hidden API keys are used.
 */
final class SiteAdapters {
    private SiteAdapters() {}

    interface Adapter {
        boolean supports(String domain);
        void apply(Document doc, Extraction ex);
    }

    static final List<Adapter> ALL = List.of(new Uzum(), new Asaxiy(), new Mediapark(), new Olx());

    static Optional<Adapter> forDomain(String domain) {
        return ALL.stream().filter(a -> a.supports(domain)).findFirst();
    }

    /** Uzum Market: SSR page (after a cookie redirect) has JSON-LD; nasiya is a segmented control with month="3". */
    static final class Uzum implements Adapter {
        public boolean supports(String d) { return d.endsWith("uzum.uz"); }

        public void apply(Document doc, Extraction ex) {
            Element seg = doc.selectFirst("[month=3][text]");
            if (seg != null) {
                MoneyParser.parse(seg.attr("text")).ifPresent(h -> {
                    ex.nasiya3mMonthly = h.amount();
                    ex.nasiyaProvider = "Uzum Nasiya";
                });
            }
            Element h1 = doc.selectFirst("h1");
            if (h1 != null && !h1.text().isBlank()) ex.title = GenericExtractors.clean(h1.text());

            // The price block is server-rendered for the exact ?skuId= in the link. JSON-LD hasVariant often lists only
            // some colours, so this is what finds the price when the linked variant is missing from it.
            Element active = doc.selectFirst(".characteristic-slider__item--active img[alt], .radio-image-wrapper.active img[alt]");
            String variant = active == null ? null : GenericExtractors.clean(active.attr("alt"));
            Element price = doc.selectFirst("[data-test-id=text__product-price]");
            if (price != null) {
                MoneyParser.parse(price.text()).ifPresent(m -> ex.add(new Candidate(0, "price block " + price.text(), m.amount(),
                        "UZS", CandidateKind.CASH, "uzum-page", 0.92, variant == null || variant.isBlank() ? null : variant)));
            }
            Element old = doc.selectFirst("[data-test-id=text__product-old-price]");
            if (old != null) {
                MoneyParser.parse(old.text() + " so'm").ifPresent(m -> ex.add(new Candidate(0, "old price " + old.text(),
                        m.amount(), "UZS", CandidateKind.OLD_PRICE, "uzum-page", 0.9, null)));
            }
        }
    }

    /** Asaxiy: JSON-LD Product/Offer; installment rows look like "1 120 000 so'm x 3 oy" (product block first). */
    static final class Asaxiy implements Adapter {
        public boolean supports(String d) { return d.endsWith("asaxiy.uz"); }

        public void apply(Document doc, Extraction ex) {
            Element main = doc.selectFirst(".product__info, .product-info, .item__main-info, main");
            if (main == null) return;
            BigDecimal cash = ex.bestCash().map(Candidate::amount).orElse(null);
            NasiyaFinder.find(main.text(), cash).ifPresent(r -> {
                ex.nasiya3mMonthly = r.monthly();
                ex.nasiya3mTotal = r.total();
            });
        }
    }

    /** Mediapark: JSON-LD has price; stock flags come from JSON-LD availability. */
    static final class Mediapark implements Adapter {
        public boolean supports(String d) { return d.endsWith("mediapark.uz"); }

        public void apply(Document doc, Extraction ex) {
            String t = doc.text().toLowerCase(Locale.ROOT);
            if (ex.availability == Availability.UNKNOWN && (t.contains("нет в наличии") || t.contains("mavjud emas"))) {
                ex.availability = Availability.OUT_OF_STOCK;
            }
        }
    }

    /** OLX: classified ads; JSON-LD Product/Offer. Ads have no installment. */
    static final class Olx implements Adapter {
        public boolean supports(String d) { return d.endsWith("olx.uz"); }

        public void apply(Document doc, Extraction ex) {
            Element h = doc.selectFirst("[data-cy=ad_title] h4, [data-cy=ad_title], h1");
            if (h != null && !h.text().isBlank()) ex.title = GenericExtractors.clean(h.text());
        }
    }
}
