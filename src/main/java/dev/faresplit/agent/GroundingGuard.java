package dev.faresplit.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hallucination check for free text: every number the model writes must appear in the facts it was
 * given. Whole numbers may be a rounding of a fact. Small counts (up to 12) are allowed.
 */
public final class GroundingGuard {

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    private GroundingGuard() {}

    public static List<String> ungroundedNumbers(String text, String facts) {
        List<Double> known = numbers(facts).stream().map(Double::parseDouble).toList();
        List<String> bad = new ArrayList<>();
        for (String token : numbers(text)) {
            double value = Double.parseDouble(token);
            boolean whole = !token.contains(".");
            if (whole && value <= 12) continue;
            double tolerance = whole ? 0.5 : 0.0051;
            if (known.stream().noneMatch(k -> Math.abs(k - value) <= tolerance)) bad.add(token);
        }
        return bad;
    }

    private static List<String> numbers(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER.matcher(s == null ? "" : s);
        while (m.find()) {
            String token = m.group().replace(",", "");
            if (token.endsWith(".")) token = token.substring(0, token.length() - 1);
            out.add(token);
        }
        return out;
    }
}
