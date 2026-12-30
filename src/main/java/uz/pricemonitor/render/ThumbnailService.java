package uz.pricemonitor.render;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.fetch.DomainLimiter;
import uz.pricemonitor.fetch.FetchResult;
import uz.pricemonitor.fetch.SafeFetcher;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Product photos are downloaded only when a card is rendered (≤1 MB, via the safe fetcher), downscaled to ≤512 px
 * and cached in data/thumbs/ for a week. Any failure returns null → the card shows a placeholder.
 */
@Component
public class ThumbnailService {
    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);
    private static final long WEEK = 7L * 86_400_000L;

    private final SafeFetcher fetcher;
    private final Path dir;

    public ThumbnailService(SafeFetcher fetcher, AppProperties props) {
        this.fetcher = fetcher;
        this.dir = props.thumbsDir();
    }

    public BufferedImage get(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) return null;
        Path file = dir.resolve(cacheName(imageUrl));
        try {
            if (Files.isRegularFile(file) && System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < WEEK) {
                return ImageIO.read(file.toFile());
            }
        } catch (Exception e) {
            log.warn("thumb cache read failed: {}", e.getMessage());
        }
        try {
            FetchResult r = fetcher.image(imageUrl);
            if (!r.ok() || r.body() == null) {
                log.info("thumb fetch {} for {}", r.status(), DomainLimiter.key(imageUrl));
                return Files.isRegularFile(file) ? ImageIO.read(file.toFile()) : null; // stale cache beats nothing
            }
            BufferedImage decoded = Thumbs.decode(r.body(), 512);
            BufferedImage thumb = Thumbs.fit(decoded, 512, 512);
            decoded.flush();
            ImageIO.write(thumb, "png", file.toFile());
            return thumb;
        } catch (Exception e) {
            log.warn("thumb decode failed for {}", imageUrl, e);
            return null;
        }
    }

    /** File name of a photo in the thumbs cache (also served to the Mini App). */
    public static String cacheName(String imageUrl) {
        return hash(imageUrl) + ".png";
    }

    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
