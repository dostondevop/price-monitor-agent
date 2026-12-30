package uz.pricemonitor.model;

/** Small shared enums kept in one file on purpose. */
public final class Enums {
    private Enums() {}

    public enum Availability { IN_STOCK, OUT_OF_STOCK, UNKNOWN }

    public enum RuleMode { ANY_DROP, FIXED, PERCENT, TARGET }

    public enum AlertType { PRICE_DROP, BACK_IN_STOCK, NEW_CHEAPEST_SHOP, NASIYA_DROP, NASIYA_DEAL }

    public enum ObsStatus { OK, FAILED, BLOCKED, UNAVAILABLE, SUSPECT }

    public enum CandidateKind { CASH, INSTALLMENT_MONTHLY, OLD_PRICE, SHIPPING, OTHER }
}
