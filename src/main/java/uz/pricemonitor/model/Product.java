package uz.pricemonitor.model;

import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.RuleMode;

import java.math.BigDecimal;

/** Row of the product table. Plain mutable holder; repositories do the mapping. */
public class Product {
    public long id;
    public long ownerUserId;
    public Long groupId;
    public String originalUrl;
    public String normalizedUrl;
    public String domain;
    public String title;
    public String variantLabel;
    public String imageUrl;
    public String offerKey;
    public String currency = "UZS";
    public RuleMode ruleMode = RuleMode.ANY_DROP;
    public BigDecimal ruleValue;
    public BigDecimal referencePrice;
    public boolean targetArmed = true;
    public BigDecimal lastPrice;
    public BigDecimal nasiya3mMonthly;
    public BigDecimal nasiya3mTotal;
    public String nasiyaProvider;
    public boolean alertOnNasiya;
    public Availability availability = Availability.UNKNOWN;
    public String extractionMethod;
    public String candidateKind;
    public BigDecimal confidence;
    public String gtin;
    public String mpn;
    public boolean enabled = true;
    public String pausedReason;
    public Long lastCheckedAt;
    public Long lastSuccessAt;
    public long nextCheckAt;
    public Integer checkIntervalMin;
    public Long unchangedSince;
    public int failCount;
    public long createdAt;
    public long updatedAt;

    public String shopName() { return Shops.name(domain); }
}
