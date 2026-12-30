package uz.pricemonitor.telegram;

import org.junit.jupiter.api.Test;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.telegram.ProductViews.Sort;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** List orders: ID, price and name in both directions; products without a price or name always go last. */
class SortOrderTest {

    private static Product p(long id, String title, Long price) {
        Product p = new Product();
        p.id = id;
        p.title = title;
        p.lastPrice = price == null ? null : BigDecimal.valueOf(price);
        return p;
    }

    private static List<Long> ids(Sort s) {
        List<Product> ps = new ArrayList<>(List.of(
                p(1, "banana", 300_000L), p(2, "Apple", 99_000L), p(3, "cherry", null), p(4, "apple pie", 1_200_000L)));
        ps.sort(s.comparator());
        return ps.stream().map(x -> x.id).toList();
    }

    @Test
    void orders() {
        assertEquals(List.of(4L, 3L, 2L, 1L), ids(Sort.ID_DESC), "default: newest first");
        assertEquals(List.of(1L, 2L, 3L, 4L), ids(Sort.ID_ASC));
        assertEquals(List.of(2L, 1L, 4L, 3L), ids(Sort.PRICE_ASC), "no price goes last");
        assertEquals(List.of(4L, 1L, 2L, 3L), ids(Sort.PRICE_DESC), "no price goes last here too");
        assertEquals(List.of(2L, 4L, 1L, 3L), ids(Sort.NAME_ASC), "case-insensitive");
        assertEquals(List.of(3L, 1L, 4L, 2L), ids(Sort.NAME_DESC));
    }

    @Test
    void parse() {
        assertEquals(Sort.PRICE_DESC, Sort.parse("price_desc"));
        assertEquals(null, Sort.parse("nonsense"));
    }
}
