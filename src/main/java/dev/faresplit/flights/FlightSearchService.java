package dev.faresplit.flights;

import dev.faresplit.FareSplitProperties;
import dev.faresplit.agent.RunContext;
import dev.faresplit.exec.ScriptRunner;
import dev.faresplit.model.Models.Kind;
import dev.faresplit.model.Models.Leg;
import dev.faresplit.model.Models.Market;
import dev.faresplit.model.Models.Quote;
import dev.faresplit.model.Models.Route;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The single door to flight prices. Runs the flight-search skill script in the caller's sandbox,
 * enforces the per-run search budget, de-duplicates identical searches, and records every result
 * in the run's quote ledger.
 */
@Service
public class FlightSearchService {

    public record SearchResult(List<Quote> quotes, String error) {}

    private final FareSplitProperties props;
    private final JsonMapper json;

    public FlightSearchService(FareSplitProperties props, JsonMapper json) {
        this.props = props;
        this.json = json;
    }

    public SearchResult search(RunContext ctx, ScriptRunner runner, Market market, Route route, Kind kind,
            int legNumber, int adults) {
        List<Leg> legs = kind == Kind.MULTI_CITY ? route.legs() : List.of(route.legs().get(legNumber - 1));
        List<Map<String, String>> legArgs = new ArrayList<>();
        for (Leg l : legs) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("from", l.from());
            m.put("to", l.to());
            m.put("date", l.date().toString());
            legArgs.add(m);
        }
        String legsJson = json.writeValueAsString(legArgs);
        String cacheKey = market.country() + "|" + market.currency() + "|" + kind + "|" + adults + "|" + legsJson;

        Object cached = ctx.searchCache.get(cacheKey);
        String raw;
        if (cached != null) {
            ctx.cacheHits.incrementAndGet();
            raw = (String) cached;
        } else {
            if (!ctx.takeSearch()) {
                return new SearchResult(List.of(), "SEARCH_BUDGET_EXHAUSTED");
            }
            List<String> args = new ArrayList<>(List.of("--mode", kind == Kind.MULTI_CITY ? "multicity" : "oneway",
                    "--legs", legsJson, "--gl", market.country(), "--currency", market.currency(),
                    "--adults", String.valueOf(adults)));
            Map<String, String> env = new LinkedHashMap<>();
            if (props.sampleData()) {
                args.add("--sample");
            } else {
                env.put("SERPAPI_KEY", props.serpapiKey());
            }
            try {
                raw = runner.run("search_flights.py", args, env);
            } catch (Exception e) {
                return new SearchResult(List.of(), "SEARCH_FAILED: " + e.getMessage());
            }
            ctx.searchCache.put(cacheKey, raw);
        }

        JsonNode node;
        try {
            node = json.readTree(raw.substring(Math.max(0, raw.indexOf('{'))));
        } catch (Exception e) {
            return new SearchResult(List.of(), "SEARCH_FAILED: unreadable script output");
        }
        if (!node.path("error").isNull() && !node.path("error").isMissingNode()) {
            return new SearchResult(List.of(), "SEARCH_FAILED: " + node.path("error").asString());
        }
        String legTag = kind == Kind.MULTI_CITY ? "MC" : "L" + legNumber;
        List<Quote> quotes = new ArrayList<>();
        int n = 1;
        for (JsonNode o : node.path("options")) {
            if (n > 4) break; // keep tool results small: the agent sees at most four options per search
            String id = market.code() + "-" + route.id() + "-" + legTag + "-" + n++;
            Quote q = new Quote(id, market, route.id(), kind, kind == Kind.MULTI_CITY ? 0 : legNumber,
                    new BigDecimal(o.path("price").asString()), o.path("currency").asString(),
                    o.path("airlines").asString(), o.path("depart").asString(), o.path("arrive").asString(),
                    o.path("duration_min").asInt(), o.path("stops").asInt(), node.path("source").asString());
            ctx.ledger.put(id, q);
            quotes.add(q);
        }
        return new SearchResult(quotes, quotes.isEmpty() ? "NO_RESULTS" : null);
    }
}
