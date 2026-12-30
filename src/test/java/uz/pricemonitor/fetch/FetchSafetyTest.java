package uz.pricemonitor.fetch;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FetchSafetyTest {

    @Test
    void rejectsPrivateAndReservedAddresses() throws Exception {
        for (String ip : List.of("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1",
                "0.0.0.0", "224.0.0.1", "::1", "fe80::1", "fc00::1", "::ffff:127.0.0.1")) {
            assertTrue(NetGuard.isUnsafe(InetAddress.getByName(ip)), ip);
        }
        assertFalse(NetGuard.isUnsafe(InetAddress.getByName("8.8.8.8")));
    }

    @Test
    void rejectsBadSchemesAndPorts() {
        for (String u : List.of("file:///C:/Windows/win.ini", "javascript:alert(1)", "data:text/html,x", "ftp://x.uz/a",
                "http://localhost/", "http://127.0.0.1:8080/", "https://user:pw@uzum.uz/")) {
            assertThrows(NetGuard.UnsafeUrlException.class, () -> NetGuard.check(u, Set.of()), u);
        }
    }

    @Test
    void urlExtractionFromSharedText() {
        String shared = "Смотри, какой товар! Samsung Galaxy A55 https://uzum.uz/ru/product/samsung-a55-123?skuId=9&utm_source=share. "
                + "И ещё asaxiy.uz/product/noutbuk-acer-1 ну и всё";
        List<String> urls = UrlTools.extractUrls(shared);
        assertEquals(2, urls.size());
        assertEquals("https://uzum.uz/ru/product/samsung-a55-123?skuId=9", UrlTools.normalize(urls.get(0)));
        assertEquals("https://asaxiy.uz/product/noutbuk-acer-1", urls.get(1));
        assertTrue(UrlTools.extractUrls("no links here").isEmpty());
    }

    @Test
    void normalizationStripsTrackingKeepsVariant() {
        assertEquals("https://mediapark.uz/products/view/x-1?variant=2",
                UrlTools.normalize("HTTPS://MediaPark.uz:443/products/view/x-1/?fbclid=1&variant=2&gclid=3&ref=tg#top"));
    }

    @Test
    void gzipBombIsCapped() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(new byte[5 * 1024 * 1024]); // 5 MB of zeros compresses to a few KB
        }
        byte[] small = bos.toByteArray();
        assertTrue(small.length < 64 * 1024);
        assertThrows(SafeFetcher.TooLargeException.class,
                () -> SafeFetcher.readCapped(new GZIPInputStream(new ByteArrayInputStream(small)), 2 * 1024 * 1024));
    }

    @Test
    void captchaPagesDetected() {
        assertTrue(SafeFetcher.looksBlocked("<html><title>Just a moment...</title><div class=cf-chl-x>".getBytes()));
        assertFalse(SafeFetcher.looksBlocked("<html><title>Samsung A55</title>".getBytes()));
    }

    @Test
    void uzumAppLinksGetLanguagePrefixAndLoseTracking() {
        assertEquals(List.of("https://uzum.uz/uz/product/2976151?skuId=10975379"), UrlTools.extractUrls(
                "Suv idish\nhttps://uzum.uz/product/2976151?skuId=10975379&utm_source=sharing&utm_medium=product_page_android]"));
        assertEquals(List.of("https://uzum.uz/uz/product/teddy-2488230?skuId=11725922"),
                UrlTools.extractUrls("[https://uzum.uz/uz/product/teddy-2488230?skuId=11725922]"));
        assertEquals("https://asaxiy.uz/product/x", UrlTools.canonical("https://asaxiy.uz/product/x"));
    }

    @Test
    void cookiesFromLoginSubdomainForParentDomainAreAccepted() {
        java.net.HttpCookie c = new java.net.HttpCookie("access_token", "x");
        c.setDomain("uzum.uz");
        assertTrue(SafeFetcher.sameSiteCookie(java.net.URI.create("https://id.uzum.uz/api/auth/redirect"), c));
        assertTrue(SafeFetcher.sameSiteCookie(java.net.URI.create("https://uzum.uz/uz/product/1"), c));
        assertFalse(SafeFetcher.sameSiteCookie(java.net.URI.create("https://evil.example/"), c));
        java.net.HttpCookie tld = new java.net.HttpCookie("a", "b");
        tld.setDomain(".uz");
        assertFalse(SafeFetcher.sameSiteCookie(java.net.URI.create("https://uzum.uz/"), tld), "public suffix cookie");
    }
}
