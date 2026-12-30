package uz.pricemonitor.extract;

import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.fetch.FetchResult;
import uz.pricemonitor.fetch.SafeFetcher;
import uz.pricemonitor.fetch.UrlTools;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Developer tool: shows exactly what the bot sees for a link (fetch status, redirects, title, every price candidate),
 * without the database or Telegram. Run the "LinkProbe" configuration in IntelliJ and put the link(s) in
 * Program arguments. Add --save to keep the downloaded HTML in target/probe/ for building a test fixture.
 */
public final class LinkProbe {
    public static void main(String[] args) throws Exception {
        boolean save = false;
        SafeFetcher fetcher = new SafeFetcher(new AppProperties());
        ExtractorService extractor = new ExtractorService();
        for (String arg : args) {
            if (arg.equals("--save")) { save = true; continue; }
            for (String url : UrlTools.extractUrls(arg)) {
                System.out.println("=== " + url);
                FetchResult r = fetcher.page(url);
                System.out.printf("status=%s http=%d final=%s bytes=%d type=%s error=%s (%d ms)%n", r.status(), r.httpStatus(),
                        r.finalUrl(), r.body() == null ? 0 : r.body().length, r.contentType(), r.error(), r.millis());
                if (save && r.body() != null) {
                    Path out = Path.of("target", "probe", UrlTools.host(url) + "-" + System.currentTimeMillis() + ".html");
                    Files.createDirectories(out.getParent());
                    Files.write(out, r.body());
                    System.out.println("saved " + out.toAbsolutePath());
                }
                if (!r.ok()) continue;
                Extraction ex = extractor.extract(r);
                System.out.println("title    : " + ex.title + (ex.variant == null ? "" : "  [" + ex.variant + "]"));
                System.out.println("image    : " + ex.imageUrl);
                System.out.println("stock    : " + ex.availability);
                System.out.println("nasiya 3m: " + ex.nasiya3mMonthly + " / total " + ex.nasiya3mTotal);
                if (ex.candidates.isEmpty()) System.out.println("candidates: NONE");
                for (Candidate c : ex.candidates) {
                    System.out.printf("  %-20s %14s %s  conf=%.2f  via %s  \"%s\"%s%n", c.kind(), c.amount().toPlainString(),
                            c.currency(), c.confidence(), c.method(), c.rawText(), c.label() == null ? "" : "  (" + c.label() + ")");
                }
            }
        }
    }

    private LinkProbe() {}
}
