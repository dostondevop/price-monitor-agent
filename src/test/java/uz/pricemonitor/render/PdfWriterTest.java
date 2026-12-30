package uz.pricemonitor.render;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PdfWriterTest {
    @Test
    void writesPagesLinksAndAValidXref() {
        PdfWriter pdf = new PdfWriter("Mahsulotlar — ro'yxat");
        for (int i = 0; i < 3; i++) {
            pdf.addPage(new BufferedImage(400, 600, BufferedImage.TYPE_INT_RGB),
                    List.of(new PdfWriter.Link(0, 100, 400, 50, "https://uzum.uz/p/" + i + "?a=(1)")));
        }
        byte[] b = pdf.finish();
        String s = new String(b, StandardCharsets.ISO_8859_1);
        assertTrue(s.startsWith("%PDF-1.4"));
        assertTrue(s.endsWith("%%EOF\n"));
        assertTrue(s.contains("/Count 3"));
        assertEquals(3, s.split("/Subtype /Link", -1).length - 1);
        assertTrue(s.contains("https://uzum.uz/p/0?a=\\(1\\)"), "parentheses escaped");

        // every xref offset must point at "N 0 obj"
        int xref = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10, s.lastIndexOf("%%EOF")).trim());
        Matcher m = Pattern.compile("(\\d{10}) 00000 n ").matcher(s.substring(xref));
        int id = 1;
        while (m.find()) {
            int off = Integer.parseInt(m.group(1));
            assertTrue(s.startsWith(id + " 0 obj", off), "object " + id + " at " + off);
            id++;
        }
        assertTrue(id > 10);
    }
}
