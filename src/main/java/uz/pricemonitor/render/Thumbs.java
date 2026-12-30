package uz.pricemonitor.render;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/** Decoding with subsampling (low memory), progressive ≤50% downscaling, and tile-colour decision. */
public final class Thumbs {
    private Thumbs() {}

    /** Decodes JPEG/PNG/WebP/GIF; large sources are subsampled while decoding so we never hold a huge bitmap. */
    public static BufferedImage decode(byte[] data, int targetMax) throws IOException {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(iis);
            if (!it.hasNext()) throw new IOException("unsupported image format");
            ImageReader r = it.next();
            try {
                r.setInput(iis, true, true);
                int w = r.getWidth(0), h = r.getHeight(0);
                if ((long) w * h > 40_000_000L) throw new IOException("image too large");
                ImageReadParam p = r.getDefaultReadParam();
                int sub = Math.max(1, Math.max(w, h) / (targetMax * 2));
                if (sub > 1) p.setSourceSubsampling(sub, sub, 0, 0);
                return r.read(0, p);
            } finally {
                r.dispose();
            }
        }
    }

    /** Progressive downscale (each step ≤ 50%) then a final bicubic step; keeps alpha. Never upscales beyond 2×. */
    public static BufferedImage fit(BufferedImage src, int maxW, int maxH) {
        double scale = Math.min((double) maxW / src.getWidth(), (double) maxH / src.getHeight());
        scale = Math.min(scale, 2.0);
        int tw = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int th = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage cur = toArgb(src);
        int w = cur.getWidth(), h = cur.getHeight();
        while (w / 2 >= tw && h / 2 >= th) {
            w /= 2;
            h /= 2;
            cur = draw(cur, w, h, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        if (w != tw || h != th) cur = draw(cur, tw, th, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        return cur;
    }

    private static BufferedImage toArgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_ARGB) return src;
        return draw(src, src.getWidth(), src.getHeight(), RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    private static BufferedImage draw(BufferedImage src, int w, int h, Object interp) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interp);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Dark tile when the photo's border is mostly transparent or dark (average luminance < 110). */
    public static boolean prefersDarkTile(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        long lum = 0;
        int n = 0, transparent = 0;
        int step = Math.max(1, Math.max(w, h) / 64);
        for (int x = 0; x < w; x += step) {
            for (int y : new int[]{0, 1, h - 2, h - 1}) {
                if (y < 0 || y >= h) continue;
                int[] r = sample(img.getRGB(x, y));
                n++; lum += r[0]; if (r[1] < 128) transparent++;
            }
        }
        for (int y = 0; y < h; y += step) {
            for (int x : new int[]{0, 1, w - 2, w - 1}) {
                if (x < 0 || x >= w) continue;
                int[] r = sample(img.getRGB(x, y));
                n++; lum += r[0]; if (r[1] < 128) transparent++;
            }
        }
        if (n == 0) return false;
        if (transparent > n * 0.3) return true;
        return lum / n < 110;
    }

    private static int[] sample(int argb) {
        int a = (argb >>> 24) & 0xff, r = (argb >> 16) & 0xff, g = (argb >> 8) & 0xff, b = argb & 0xff;
        return new int[]{(int) (0.2126 * r + 0.7152 * g + 0.0722 * b), a};
    }
}
