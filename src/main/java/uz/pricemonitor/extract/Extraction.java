package uz.pricemonitor.extract;

import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Everything extracted from one page. */
public class Extraction {
    public String finalUrl;
    public String title;
    public String variant;
    public String imageUrl;
    public String brand;
    public String gtin;
    public String mpn;
    public Availability availability = Availability.UNKNOWN;
    public BigDecimal nasiya3mMonthly;
    public BigDecimal nasiya3mTotal;
    public String nasiyaProvider;
    public final List<Candidate> candidates = new ArrayList<>();

    public void add(Candidate c) {
        if (c.amount() == null || c.amount().signum() <= 0) return;
        for (int i = 0; i < candidates.size(); i++) {
            Candidate e = candidates.get(i);
            if (e.amount().compareTo(c.amount()) == 0 && e.kind() == c.kind()) {
                // Same amount seen twice: keep the more certain reading (e.g. Uzum's price block for the linked colour
                // beats another colour's JSON-LD offer that happens to cost the same).
                if (c.confidence() > e.confidence()) candidates.set(i, c);
                return;
            }
        }
        candidates.add(c);
    }

    public List<Candidate> cashCandidates() {
        return candidates.stream().filter(c -> c.kind() == CandidateKind.CASH)
                .sorted(Comparator.comparingDouble(Candidate::confidence).reversed()).toList();
    }

    public Optional<Candidate> bestCash() {
        return cashCandidates().stream().findFirst();
    }

    /** Renumbers candidates 1..n by confidence (cash first). */
    public void finish() {
        List<Candidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing((Candidate c) -> c.kind() != CandidateKind.CASH)
                .thenComparing(Comparator.comparingDouble(Candidate::confidence).reversed()));
        candidates.clear();
        int n = 1;
        for (Candidate c : sorted) {
            if (n > 12) break;
            candidates.add(c.withNumber(n++));
        }
    }

    /** Finds the candidate matching a stored offer key; falls back to the best cash candidate. */
    public Optional<Candidate> matching(String offerKey) {
        if (offerKey != null) {
            for (Candidate c : candidates) if (offerKey.equals(c.offerKey())) return Optional.of(c);
        }
        return bestCash();
    }
}
