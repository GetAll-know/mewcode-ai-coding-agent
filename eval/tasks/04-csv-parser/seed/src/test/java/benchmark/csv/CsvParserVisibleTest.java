package benchmark.csv;

import java.util.List;

public final class CsvParserVisibleTest {

    public static void main(String[] args) {
        expect(List.of("a", "b", "c"), CsvParser.parseLine("a,b,c"));
        expect(List.of("a", "", ""), CsvParser.parseLine("a,,"));
        expect(List.of("hello", "world"), CsvParser.parseLine("\"hello\",world"));
    }

    private static void expect(List<String> expected, List<String> actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected=" + expected + ", actual=" + actual);
    }
}
