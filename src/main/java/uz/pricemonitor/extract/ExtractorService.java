package uz.pricemonitor.extract;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Component;
import uz.pricemonitor.fetch.FetchResult;
import uz.pricemonitor.fetch.UrlTools;
import uz.pricemonitor.model.Enums.CandidateKind;
import uz.pricemonitor.model.Shops;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extractor order: site adapter, JSON-LD, Open Graph/meta, visible HTML patterns. Manual entry is the bot's fallback.
 * Installment amounts are never offered as the cash price.
 */
@Component
public class ExtractorService {
    private static final Pattern SKU = Pattern.compile("[?&](?:skuId|sku|variant)=([\\w-]+)");

    public Extraction extract(FetchResult page) {
        return extract(page.finalUrl(), page.text());
    }

    public Extraction extract(String url, String html) {
        Extraction ex = new Extraction();
        ex.finalUrl = url;
        Document doc = Jsoup.parse(html, url);
        String domain = Shops.baseDomain(UrlTools.host(url));
        Matcher m = SKU.matcher(url);
        String skuHint = m.find() ? m.group(1) : null;

        GenericExtractors.jsonLd(doc, ex, skuHint);
        GenericExtractors.meta(doc, ex);
        Optional<SiteAdapters.Adapter> adapter = SiteAdapters.forDomain(domain);
        adapter.ifPresent(a -> a.apply(doc, ex));
        if (ex.cashCandidates().isEmpty() || ex.cashCandidates().get(0).confidence() < 0.7) {
            GenericExtractors.html(doc, ex);
        }

        // Generic nasiya when no adapter found it: look in the page text with the cash price as plausibility guard.
        BigDecimal cash = ex.bestCash().map(Candidate::amount).orElse(null);
        if (ex.nasiya3mMonthly == null) {
            NasiyaFinder.find(doc.body() == null ? "" : doc.body().text(), cash).ifPresent(r -> {
                ex.nasiya3mMonthly = r.monthly();
                ex.nasiya3mTotal = r.total();
            });
        } else if (!NasiyaFinder.plausibleMonthly(ex.nasiya3mMonthly, cash)) {
            ex.nasiya3mMonthly = null; // adapter value does not fit the cash price: show "—" rather than a wrong figure
            ex.nasiya3mTotal = null;
        }
        // An amount equal to the nasiya monthly payment is never a cash candidate.
        if (ex.nasiya3mMonthly != null) {
            BigDecimal n = ex.nasiya3mMonthly;
            ex.candidates.replaceAll(c -> c.kind() == CandidateKind.CASH && c.amount().compareTo(n) == 0
                    ? new Candidate(c.number(), c.rawText(), c.amount(), c.currency(), CandidateKind.INSTALLMENT_MONTHLY,
                    c.method(), c.confidence(), c.label())
                    : c);
        }
        // UZS is the default for known Uzbek shops when the page shows "so'm" without an ISO code.
        ex.candidates.replaceAll(c -> c.currency().equals("UNKNOWN") && domain.endsWith(".uz")
                ? new Candidate(c.number(), c.rawText(), c.amount(), "UZS", c.kind(), c.method(), c.confidence() - 0.05, c.label())
                : c);
        if (ex.title == null || ex.title.isBlank()) ex.title = domain;
        ex.variant = VariantGuesser.guess(ex.title);
        if (ex.imageUrl != null && ex.imageUrl.startsWith("//")) ex.imageUrl = "https:" + ex.imageUrl;
        ex.finish();
        return ex;
    }
}
