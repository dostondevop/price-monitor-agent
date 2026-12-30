package uz.pricemonitor.extract;

import uz.pricemonitor.model.Enums.CandidateKind;

import java.math.BigDecimal;

/** One price found on a page. Raw text is capped at 200 chars. */
public record Candidate(int number, String rawText, BigDecimal amount, String currency, CandidateKind kind,
                        String method, double confidence, String label) {

    public Candidate {
        if (rawText != null && rawText.length() > 200) rawText = rawText.substring(0, 200);
    }

    public Candidate withNumber(int n) {
        return new Candidate(n, rawText, amount, currency, kind, method, confidence, label);
    }

    /** Identifies "the same offer" on later checks: method + kind (+ label). */
    public String offerKey() {
        return method + "|" + kind + (label == null ? "" : "|" + label);
    }
}
