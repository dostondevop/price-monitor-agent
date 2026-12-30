package uz.pricemonitor.render;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

/**
 * Bundled Inter (OFL) loaded from /fonts inside the JAR and registered with GraphicsEnvironment.
 * Never relies on Windows system fonts. Missing weights fall back to the nearest bundled weight
 * (heavier weights then get Java2D's synthetic emboldening).
 */
public final class Fonts {
    private static final Logger log = LoggerFactory.getLogger(Fonts.class);

    public enum Weight { REGULAR("Regular"), MEDIUM("Medium"), SEMIBOLD("SemiBold"), BOLD("Bold"), EXTRABOLD("ExtraBold");
        final String file;
        Weight(String file) { this.file = file; }
    }

    private static final Map<Weight, Font> BASE = new EnumMap<>(Weight.class);
    private static final Map<Weight, Boolean> SYNTHETIC_BOLD = new EnumMap<>(Weight.class);
    private static volatile boolean loaded;

    private Fonts() {}

    private static synchronized void load() {
        if (loaded) return;
        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        Map<Weight, Font> found = new EnumMap<>(Weight.class);
        for (Weight w : Weight.values()) {
            for (String ext : new String[]{".ttf", ".otf"}) {
                try (InputStream in = Fonts.class.getResourceAsStream("/fonts/Inter-" + w.file + ext)) {
                    if (in == null) continue;
                    Font f = Font.createFont(Font.TRUETYPE_FONT, in);
                    ge.registerFont(f);
                    found.put(w, f);
                    break;
                } catch (Exception e) {
                    log.warn("Cannot load font Inter-{}{}: {}", w.file, ext, e.getMessage());
                }
            }
        }
        Font fallback = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        for (Weight w : Weight.values()) {
            Font f = found.get(w);
            boolean synth = false;
            if (f == null) {
                f = switch (w) {
                    case MEDIUM -> first(found, Weight.REGULAR, Weight.SEMIBOLD);
                    case BOLD -> first(found, Weight.SEMIBOLD, Weight.EXTRABOLD, Weight.MEDIUM, Weight.REGULAR);
                    case EXTRABOLD -> first(found, Weight.BOLD, Weight.SEMIBOLD, Weight.MEDIUM, Weight.REGULAR);
                    case SEMIBOLD -> first(found, Weight.BOLD, Weight.MEDIUM, Weight.REGULAR);
                    case REGULAR -> first(found, Weight.MEDIUM, Weight.SEMIBOLD);
                };
                synth = (w == Weight.BOLD || w == Weight.EXTRABOLD) && !found.containsKey(Weight.BOLD)
                        && !found.containsKey(Weight.EXTRABOLD);
                if (f == null) {
                    f = fallback;
                    synth = w.ordinal() >= Weight.SEMIBOLD.ordinal();
                }
            }
            BASE.put(w, f);
            SYNTHETIC_BOLD.put(w, synth);
        }
        if (found.isEmpty()) log.warn("Inter fonts not bundled - cards use the JDK SansSerif fallback. Run scripts/fetch-fonts.ps1.");
        Font probe = BASE.get(Weight.REGULAR);
        if (!probe.canDisplay('ʻ') || !probe.canDisplay('Ж') || !probe.canDisplay('\'')) {
            log.warn("Font {} lacks glyphs for ʻ / Cyrillic", probe.getFontName());
        }
        loaded = true;
    }

    private static Font first(Map<Weight, Font> found, Weight... order) {
        for (Weight w : order) if (found.containsKey(w)) return found.get(w);
        return null;
    }

    public static Font get(Weight w, float size) {
        if (!loaded) load();
        Font f = BASE.get(w);
        return Boolean.TRUE.equals(SYNTHETIC_BOLD.get(w)) ? f.deriveFont(Font.BOLD, size) : f.deriveFont(size);
    }

    public static boolean hasRealInter() {
        if (!loaded) load();
        return BASE.get(Weight.REGULAR).getFamily().toLowerCase().contains("inter");
    }
}
