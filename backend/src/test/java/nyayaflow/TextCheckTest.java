package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TextCheckTest {
    @ParameterizedTest @CsvSource(delimiter = '|', value = {
        "DATE   | 2026-04-03 | 03/04/2026          | MATCH",
        "DATE   | 2026-03-04 | 03/04/2026          | MISMATCH",   // read month-first
        "DATE   | 2026-04-03 | 3 April 2026        | MATCH",
        "DATE   | 2026-04-03 | 03.04.26            | MATCH",
        "DATE   | 2026-03-05 | ०५/०३/२०२६          | MATCH",
        "DATE   | 2026-03-06 | 05/03/2026          | MISMATCH",
        "AMOUNT | 150000     | ₹1,50,000/-         | MATCH",
        "AMOUNT | 150000     | ₹1,05,000/-         | MISMATCH",
        "AMOUNT | 1          | Rs. 3,00,000/-      | MISMATCH",
        "AMOUNT | 287300     | Rs. 2,87,300.00     | MATCH",
        "AMOUNT | 240000     | २,४०,०००            | MATCH",
        "AMOUNT | 300000     | Three Lakh Only     | NOT_CHECKED",
        "INTEGER| 15         | within 15 days      | MATCH"})
    void valueAgreesWithQuote(String type, String value, String quote, String expected) {
        assertEquals(expected, TextCheck.value(type, value, quote));
    }

    @ParameterizedTest @CsvSource({"DATE,2026-02-30", "DATE,30/02/2026", "AMOUNT,'1,50,000'", "AMOUNT,-5", "INTEGER,fifteen", "TEXT,' '"})
    void badValuesAreRefused(String type, String value) { assertFalse(TextCheck.wellFormed(type, value)); }

    @Test void quotesAreComparedWithThePage() {
        assertEquals("MATCH", TextCheck.quote("सुनीता यादव", "परिवादी: सुनीता यादव"));
        assertEquals("PARTIAL", TextCheck.quote("सुनीता यादव", "Pay सुनीता याढव or order"));
        assertEquals("MISMATCH", TextCheck.quote("Rohit Sehgal", "Arvind Malhotra"));
        assertEquals("MISMATCH", TextCheck.quote("4,12,750", ""));
    }

    @Test void highlightCoversOnlyTheQuotedWords() {
        var words = List.of(new Ocr.Word("Date:", new double[] {.1, .1, .2, .12}), new Ocr.Word("5", new double[] {.21, .1, .23, .12}),
            new Ocr.Word("March", new double[] {.24, .1, .3, .12}), new Ocr.Word("2026", new double[] {.31, .1, .4, .12}));
        assertArrayEquals(new double[] {.21, .1, .4, .12}, TextCheck.box(words, "5 March 2026"));
        assertArrayEquals(new double[] {.1, .1, .4, .12}, TextCheck.box(words, "nothing alike"));
    }

    @Test void ocrLinesKeepTheirPlace() {
        String row = "5\t1\t1\t1\t1\t1\t100\t200\t50\t20\t90\tHello\n5\t1\t1\t1\t1\t2\t160\t200\t40\t20\t90\tthere\n5\t1\t1\t1\t2\t1\t100\t240\t50\t20\t90\tNext\n";
        var lines = Ocr.parse(row, 2, 1000, 1000);
        assertEquals(List.of("p2-l01", "p2-l02"), lines.stream().map(Ocr.Line::key).toList());
        assertEquals("Hello there", lines.getFirst().text());
        assertArrayEquals(new double[] {.1, .2, .15, .22}, lines.getFirst().words().getFirst().b());
    }

    @Test void fileTypeComesFromTheContent() {
        assertEquals("application/pdf", Ocr.mediaType("%PDF-1.7".getBytes()));
        assertNull(Ocr.mediaType("<html><script>".getBytes()));
        assertNull(Ocr.mediaType(new byte[0]));
    }
}
