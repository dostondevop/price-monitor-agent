package uz.pricemonitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@ConfigurationProperties(prefix = "pm")
public class AppProperties {

    private String dataDir;
    private Telegram telegram = new Telegram();
    private int intervalMinutes = 5;
    private boolean adaptiveInterval = false; // every product every interval, 24/7
    private int maxConcurrentFetches = 2;
    private int requestTimeoutSeconds = 30;
    private int maxResponseBytes = 2 * 1024 * 1024;
    private int digestCoalesceMinutes = 10;
    private String quietHours = "off"; // alerts go out 24/7; /quiet 23-08 turns a quiet window on per user
    private String timezone = "Asia/Tashkent";
    private int sanityDropPercent = 40;
    private double nasiyaDealMaxMarkupPercent = 5.0; // 3-month nasiya at most this % over cash = good deal
    private String healthcheckUrl;
    private boolean referenceFollowIncreases = false;
    private int domainMinIntervalSec = 20;
    private boolean backOnlineNotice = true;
    private int retentionFullDays = 90;
    private int retentionDailyDays = 730;
    private String allowedPorts = "";
    /** Mini App web server port on 127.0.0.1 (0 = off). Only reachable from outside through the tunnel. */
    private int webappPort = 8787;
    /** Fixed public https URL of the Mini App (e.g. a named tunnel or a server). Empty = use the quick tunnel. */
    private String webappUrl = "";
    /** Start a Cloudflare quick tunnel (cloudflared) automatically when no webappUrl is set. */
    private boolean webappTunnel = true;
    /** Path to cloudflared.exe; empty = look in PATH and the usual install folders. */
    private String cloudflaredPath = "";

    public int getWebappPort() { return webappPort; }
    public void setWebappPort(int webappPort) { this.webappPort = webappPort; }
    public String getWebappUrl() { return webappUrl; }
    public void setWebappUrl(String webappUrl) { this.webappUrl = webappUrl; }
    public boolean isWebappTunnel() { return webappTunnel; }
    public void setWebappTunnel(boolean webappTunnel) { this.webappTunnel = webappTunnel; }
    public String getCloudflaredPath() { return cloudflaredPath; }
    public void setCloudflaredPath(String cloudflaredPath) { this.cloudflaredPath = cloudflaredPath; }

    public static class Telegram {
        private String token;
        private String allowedUserIds;

        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
        public String getAllowedUserIds() { return allowedUserIds; }
        public void setAllowedUserIds(String allowedUserIds) { this.allowedUserIds = allowedUserIds; }

        public Set<Long> allowedIds() {
            if (allowedUserIds == null || allowedUserIds.isBlank()) return Set.of();
            return Arrays.stream(allowedUserIds.split("[,;\\s]+"))
                    .filter(s -> !s.isBlank())
                    .map(String::trim)
                    .map(Long::parseLong)
                    .collect(Collectors.toUnmodifiableSet());
        }

        @Override
        public String toString() { return "Telegram{token=***, allowedUserIds=" + allowedUserIds + "}"; }
    }

    // ---- derived helpers ----
    public Path dataPath() { return Path.of(dataDir); }
    public Path thumbsDir() { return dataPath().resolve("data").resolve("thumbs"); }
    public Path cardsDir() { return dataPath().resolve("data").resolve("cards"); }
    public Path backupsDir() { return dataPath().resolve("backups"); }
    public ZoneId zone() { return ZoneId.of(timezone); }

    /** Returns {start, end} or null when quiet hours are disabled ("off"/empty). */
    public LocalTime[] quietWindow(String override) {
        String v = override != null ? override : quietHours;
        if (v == null || v.isBlank() || v.equalsIgnoreCase("off")) return null;
        String[] p = v.split("-");
        return new LocalTime[]{LocalTime.parse(normalizeTime(p[0])), LocalTime.parse(normalizeTime(p[1]))};
    }

    private static String normalizeTime(String t) {
        String s = t.trim();
        if (!s.contains(":")) s = s + ":00";
        if (s.indexOf(':') == 1) s = "0" + s;
        return s;
    }

    public Set<Integer> allowedPortSet() {
        if (allowedPorts == null || allowedPorts.isBlank()) return Set.of();
        return Arrays.stream(allowedPorts.split("[,;\\s]+")).filter(s -> !s.isBlank())
                .map(Integer::parseInt).collect(Collectors.toUnmodifiableSet());
    }

    // ---- getters / setters ----
    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public Telegram getTelegram() { return telegram; }
    public void setTelegram(Telegram telegram) { this.telegram = telegram; }
    public int getIntervalMinutes() { return intervalMinutes; }
    public void setIntervalMinutes(int intervalMinutes) { this.intervalMinutes = intervalMinutes; }
    public boolean isAdaptiveInterval() { return adaptiveInterval; }
    public void setAdaptiveInterval(boolean adaptiveInterval) { this.adaptiveInterval = adaptiveInterval; }
    public int getMaxConcurrentFetches() { return maxConcurrentFetches; }
    public void setMaxConcurrentFetches(int maxConcurrentFetches) { this.maxConcurrentFetches = maxConcurrentFetches; }
    public int getRequestTimeoutSeconds() { return requestTimeoutSeconds; }
    public void setRequestTimeoutSeconds(int requestTimeoutSeconds) { this.requestTimeoutSeconds = requestTimeoutSeconds; }
    public int getMaxResponseBytes() { return maxResponseBytes; }
    public void setMaxResponseBytes(int maxResponseBytes) { this.maxResponseBytes = maxResponseBytes; }
    public int getDigestCoalesceMinutes() { return digestCoalesceMinutes; }
    public void setDigestCoalesceMinutes(int digestCoalesceMinutes) { this.digestCoalesceMinutes = digestCoalesceMinutes; }
    public String getQuietHours() { return quietHours; }
    public void setQuietHours(String quietHours) { this.quietHours = quietHours; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public int getSanityDropPercent() { return sanityDropPercent; }
    public double getNasiyaDealMaxMarkupPercent() { return nasiyaDealMaxMarkupPercent; }
    public void setNasiyaDealMaxMarkupPercent(double v) { this.nasiyaDealMaxMarkupPercent = v; }
    public void setSanityDropPercent(int sanityDropPercent) { this.sanityDropPercent = sanityDropPercent; }
    public String getHealthcheckUrl() { return healthcheckUrl; }
    public void setHealthcheckUrl(String healthcheckUrl) { this.healthcheckUrl = healthcheckUrl; }
    public boolean isReferenceFollowIncreases() { return referenceFollowIncreases; }
    public void setReferenceFollowIncreases(boolean v) { this.referenceFollowIncreases = v; }
    public int getDomainMinIntervalSec() { return domainMinIntervalSec; }
    public void setDomainMinIntervalSec(int domainMinIntervalSec) { this.domainMinIntervalSec = domainMinIntervalSec; }
    public boolean isBackOnlineNotice() { return backOnlineNotice; }
    public void setBackOnlineNotice(boolean backOnlineNotice) { this.backOnlineNotice = backOnlineNotice; }
    public int getRetentionFullDays() { return retentionFullDays; }
    public void setRetentionFullDays(int retentionFullDays) { this.retentionFullDays = retentionFullDays; }
    public int getRetentionDailyDays() { return retentionDailyDays; }
    public void setRetentionDailyDays(int retentionDailyDays) { this.retentionDailyDays = retentionDailyDays; }
    public String getAllowedPorts() { return allowedPorts; }
    public void setAllowedPorts(String allowedPorts) { this.allowedPorts = allowedPorts; }
}
