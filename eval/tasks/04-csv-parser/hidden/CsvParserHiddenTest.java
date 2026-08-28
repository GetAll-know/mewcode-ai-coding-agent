package benchmark.csv;

import java.util.List;

public final class CsvParserHiddenTest {

    public static void main(String[] args) {
        expect(List.of("a,b", "c"), CsvParser.parseLine("\"a,b\",c"));
        expect(List.of("He said \"Hi\"", "ok"), CsvParser.parseLine("\"He said \"\"Hi\"\"\",ok"));
        expect(List.of("", "", ""), CsvParser.parseLine(",,"));
        expect(List.of("plain", "quoted,value", ""), CsvParser.parseLine("plain,\"quoted,value\","));
        expect(List.of(""), CsvParser.parseLine("\"\""));
        try {
            CsvParser.parseLine("a,\"broken");
            throw new AssertionError("unclosed quote must fail");
        } catch (IllegalArgumentException expected) {
        }
        System.out.println("PASS");
    }

    private static void expect(List<String> expected, List<String> actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected=" + expected + ", actual=" + actual);
    }
}
