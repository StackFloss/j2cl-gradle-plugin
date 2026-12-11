package org.treblereel.j2cl.gradle.worker;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** What {@code j2clTest}'s worker found, for the task to report; also written as JUnit XML for CI tools. */
public final class TestResults {
    public List<Entry> tests = new ArrayList<>();
    /** Test classes compiled but not run ({@code skipTests}). */
    public List<String> notRun = new ArrayList<>();

    public static final class Entry {
        public String testClass;
        public boolean passed;
        public String message;
        public String log;
        public long millis;
    }

    public List<Entry> failures() {
        return tests.stream().filter(entry -> !entry.passed).toList();
    }

    static TestResults of(Iterable<J2clTestRunner.TestResult> results) {
        TestResults out = new TestResults();
        for (J2clTestRunner.TestResult result : results) {
            Entry entry = new Entry();
            entry.testClass = result.testClass();
            entry.passed = result.passed();
            entry.message = result.message();
            entry.log = result.log();
            entry.millis = result.millis();
            out.tests.add(entry);
        }
        return out;
    }

    /**
     * Writes {@code TEST-<class>.xml} per test class. The browser reports only whether a whole class passed, so each
     * report holds one test case named after the class, with the browser's log as its output.
     */
    void writeJUnitReports(Path dir) {
        try {
            Files.createDirectories(dir);
            for (Entry entry : tests) {
                String seconds = String.format(Locale.ROOT, "%.3f", entry.millis / 1000.0);
                StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
                xml.append("<testsuite name=\"").append(escape(entry.testClass)).append("\" tests=\"1\" failures=\"")
                        .append(entry.passed ? 0 : 1).append("\" errors=\"0\" skipped=\"0\" time=\"").append(seconds)
                        .append("\">\n");
                xml.append("  <testcase name=\"").append(escape(entry.testClass)).append("\" classname=\"")
                        .append(escape(entry.testClass)).append("\" time=\"").append(seconds).append("\"");
                if (entry.passed) {
                    xml.append("/>\n");
                } else {
                    xml.append(">\n    <failure message=\"").append(escape(entry.message)).append("\">")
                            .append(escape(entry.log)).append("</failure>\n  </testcase>\n");
                }
                xml.append("  <system-out>").append(escape(entry.log)).append("</system-out>\n</testsuite>\n");
                Files.writeString(dir.resolve("TEST-" + entry.testClass + ".xml"), xml, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write test reports to " + dir, e);
        }
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> {
                    // XML 1.0 forbids most control characters, which browser logs can contain.
                    if (c == '\t' || c == '\n' || c == '\r' || c >= 0x20) {
                        out.appendCodePoint(c);
                    }
                }
            }
        });
        return out.toString();
    }
}
