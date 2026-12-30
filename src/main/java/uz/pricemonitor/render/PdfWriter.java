package uz.pricemonitor.render;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A tiny PDF writer: every page is one rendered card (embedded as JPEG) plus clickable link areas.
 * No PDF library needed; pages are added one at a time so only one card image is in memory at once.
 */
public final class PdfWriter {
    /** A clickable rectangle in image pixels (top-left origin). */
    public record Link(int x, int y, int w, int h, String url) {}

    private static final float PAGE_W = 595f; // A4 width in points; height follows the card's aspect ratio

    private final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
    private final List<Integer> offsets = new ArrayList<>(); // offsets[i] = byte offset of object i+1
    private final List<Integer> pageIds = new ArrayList<>();
    private final String title;

    public PdfWriter(String title) {
        this.title = title;
        raw("%PDF-1.4\n%âãÏÓ\n");
        offsets.add(-1); // 1: catalog, written at the end
        offsets.add(-1); // 2: page tree, written at the end
    }

    public void addPage(BufferedImage img, List<Link> links) {
        int w = img.getWidth(), h = img.getHeight();
        float s = PAGE_W / w;
        float pageH = h * s;
        byte[] jpg = jpeg(img);

        int imageId = obj("<< /Type /XObject /Subtype /Image /Width " + w + " /Height " + h
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length " + jpg.length + " >>", jpg);
        byte[] content = ("q " + f(PAGE_W) + " 0 0 " + f(pageH) + " 0 0 cm /Im0 Do Q").getBytes(StandardCharsets.US_ASCII);
        int contentId = obj("<< /Length " + content.length + " >>", content);
        StringBuilder annots = new StringBuilder();
        for (Link l : links) {
            if (l.url() == null || l.url().isBlank()) continue;
            float x0 = l.x() * s, x1 = (l.x() + l.w()) * s;
            float y1 = pageH - l.y() * s, y0 = pageH - (l.y() + l.h()) * s;
            int id = obj("<< /Type /Annot /Subtype /Link /Rect [" + f(x0) + " " + f(y0) + " " + f(x1) + " " + f(y1)
                    + "] /Border [0 0 0] /A << /S /URI /URI " + pdfString(l.url()) + " >> >>", null);
            annots.append(id).append(" 0 R ");
        }
        int pageId = obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(PAGE_W) + " " + f(pageH) + "]"
                + " /Resources << /XObject << /Im0 " + imageId + " 0 R >> >> /Contents " + contentId + " 0 R"
                + (annots.isEmpty() ? "" : " /Annots [" + annots.toString().trim() + "]") + " >>", null);
        pageIds.add(pageId);
        img.flush();
    }

    public int pages() { return pageIds.size(); }

    public byte[] finish() {
        StringBuilder kids = new StringBuilder();
        for (int id : pageIds) kids.append(id).append(" 0 R ");
        writeAt(2, "<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count " + pageIds.size() + " >>");
        writeAt(1, "<< /Type /Catalog /Pages 2 0 R >>");
        int infoId = obj("<< /Title " + pdfString(title) + " /Producer (Price Monitor) >>", null);
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (offsets.size() + 1) + "\n0000000000 65535 f \n");
        for (int off : offsets) x.append(String.format("%010d 00000 n \n", off));
        x.append("trailer\n<< /Size ").append(offsets.size() + 1).append(" /Root 1 0 R /Info ").append(infoId)
                .append(" 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        raw(x.toString());
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ internals
    private int obj(String dict, byte[] stream) {
        offsets.add(out.size());
        int id = offsets.size();
        raw(id + " 0 obj\n" + dict + "\n");
        if (stream != null) {
            raw("stream\n");
            out.writeBytes(stream);
            raw("\nendstream\n");
        }
        raw("endobj\n");
        return id;
    }

    private void writeAt(int id, String dict) {
        offsets.set(id - 1, out.size());
        raw(id + " 0 obj\n" + dict + "\nendobj\n");
    }

    private void raw(String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String f(float v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    /** Literal string; non-ASCII as UTF-16BE hex so titles in any language survive. */
    static String pdfString(String s) {
        boolean ascii = s.chars().allMatch(c -> c >= 32 && c < 127);
        if (ascii) return "(" + s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")";
        StringBuilder hex = new StringBuilder("<FEFF");
        for (byte b : s.getBytes(StandardCharsets.UTF_16BE)) hex.append(String.format("%02X", b & 0xff));
        return hex.append('>').toString();
    }

    private static byte[] jpeg(BufferedImage img) {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(512 * 1024);
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(bytes)) {
            w.setOutput(ios);
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.9f);
            w.write(null, new IIOImage(img, null, null), p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            w.dispose();
        }
        return bytes.toByteArray();
    }
}
