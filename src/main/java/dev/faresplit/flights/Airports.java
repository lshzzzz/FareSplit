package dev.faresplit.flights;

import dev.faresplit.model.Models.Airport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** The fixed list of airports the app supports. Agents can only use codes from this list. */
@Component
public class Airports {

    private final Map<String, Airport> byCode = new LinkedHashMap<>();

    public Airports() throws IOException {
        new ClassPathResource("airports.csv").getContentAsString(StandardCharsets.UTF_8).lines()
                .filter(l -> !l.isBlank()).map(l -> l.split(","))
                .forEach(p -> byCode.put(p[0], new Airport(p[0], p[1], p[2], p[3])));
    }

    public Airport get(String code) {
        return code == null ? null : byCode.get(code.toUpperCase(Locale.ROOT));
    }

    public List<Airport> search(String query) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).strip();
        return byCode.values().stream()
                .filter(a -> a.code().toLowerCase(Locale.ROOT).equals(q) || a.city().toLowerCase(Locale.ROOT).contains(q))
                .limit(5).toList();
    }
}
