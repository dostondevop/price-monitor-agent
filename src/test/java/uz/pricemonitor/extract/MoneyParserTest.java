package uz.pricemonitor.extract;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class MoneyParserTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "3 999 000 so'm|3999000|UZS",
            "3 999 000 soʻm|3999000|UZS",
            "3 999 000 so‘m|3999000|UZS",
            "3.999.000 сум|3999000|UZS",
            "1,250,000 sum|1250000|UZS",
            "UZS 7 290 000|7290000|UZS",
            "405 000 сўм|405000|UZS",
            "$ 1 299|1299|USD",
            "2059000.00 UZS|2059000|UZS"})
    void parsesUzbekFormats(String text, String amount, String currency) {
        MoneyParser.Hit h = MoneyParser.parse(text).orElseThrow();
        assertEquals(0, new BigDecimal(amount).compareTo(h.amount()));
        assertEquals(currency, h.currency());
    }

    @Test
    void missingPriceIsEmptyNeverZero() {
        assertTrue(MoneyParser.parse("Narxi so'rov bo'yicha").isEmpty());
        assertTrue(MoneyParser.parse("").isEmpty());
        assertTrue(MoneyParser.fromJson("0").isEmpty());
        assertTrue(MoneyParser.fromJson(null).isEmpty());
    }

    @Test
    void decimalsKept() {
        assertEquals(new BigDecimal("12.5"), MoneyParser.parseNumber("12,50").orElseThrow());
    }
}
