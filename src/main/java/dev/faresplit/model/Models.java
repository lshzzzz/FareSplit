package dev.faresplit.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Plain data passed between agents. Agents exchange these records, never raw chat transcripts. */
public final class Models {

    private Models() {}

    public record Airport(String code, String city, String country, String currency) {}

    public record Stop(String airport, int nights) {}

    public record TripRequest(String origin, List<Stop> stops, LocalDate startDate, int adults, boolean allowReorder) {}

    public record Leg(int number, String from, String to, LocalDate date) {}

    /** One ordering of the stops. R1 is the order the traveller asked for. */
    public record Route(String id, List<String> stopOrder, List<Leg> legs) {
        public String path() {
            StringBuilder sb = new StringBuilder(legs.get(0).from());
            legs.forEach(l -> sb.append("→").append(l.to()));
            return sb.toString();
        }
    }

    /** A point of sale: the country a ticket is bought from and its currency. */
    public record Market(String country, String currency) {
        public String code() {
            return country.toUpperCase();
        }
    }

    public enum Kind { MULTI_CITY, ONE_WAY }

    /** One priced option returned by the flight-search skill. The only source of prices in the app. */
    public record Quote(String id, Market market, String routeId, Kind kind, int legNumber, BigDecimal price,
            String currency, String airlines, String depart, String arrive, int durationMin, int stops, String source) {}

    public record DeskPick(String routeId, String multiCityQuoteId, List<String> oneWayQuoteIds) {}

    public record DeskAnswer(List<DeskPick> picks, String notes) {}

    /** One way to buy the trip, with a total converted to the home currency. */
    public record Option(String id, String strategy, String routeId, String routePath, String payIn,
            BigDecimal totalHome, BigDecimal savingHome, BigDecimal savingPercent, List<String> quoteIds,
            List<String> parts, boolean baseline) {}

    public record AgentStats(String agent, String stopReason, int steps, int toolCalls, int promptTokens,
            int completionTokens, boolean usedFallback) {}

    public record Advice(String headline, String recommendation, List<String> risks, boolean grounded) {}

    public record FareReport(TripRequest trip, String homeCurrency, boolean sampleData, List<Option> options,
            Advice advice, List<AgentStats> agents, Map<String, Object> usage, List<String> warnings) {}
}
