package dev.faresplit.flights;

import dev.faresplit.model.Models.Airport;
import dev.faresplit.model.Models.Leg;
import dev.faresplit.model.Models.Market;
import dev.faresplit.model.Models.Route;
import dev.faresplit.model.Models.Stop;
import dev.faresplit.model.Models.TripRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Plain code, no LLM: turns a trip into routes and markets, and validates the request. */
@Component
public class TripPlanner {

    private final Airports airports;

    public TripPlanner(Airports airports) {
        this.airports = airports;
    }

    /** Returns problems found; empty means the request is usable. */
    public List<String> validate(TripRequest t, LocalDate today) {
        List<String> problems = new ArrayList<>();
        if (t == null) return List.of("no trip was returned");
        if (airports.get(t.origin()) == null) problems.add("origin '" + t.origin() + "' is not a supported airport code");
        if (t.stops() == null || t.stops().isEmpty() || t.stops().size() > 3) {
            problems.add("there must be 1 to 3 stops");
        } else {
            for (Stop s : t.stops()) {
                if (airports.get(s.airport()) == null) problems.add("stop '" + s.airport() + "' is not a supported airport code");
                if (s.nights() < 1 || s.nights() > 30) problems.add("nights at " + s.airport() + " must be 1 to 30");
                if (s.airport() != null && s.airport().equalsIgnoreCase(t.origin())) problems.add("a stop cannot be the origin");
            }
        }
        if (t.startDate() == null || !t.startDate().isAfter(today) || t.startDate().isAfter(today.plusDays(330))) {
            problems.add("startDate must be after " + today + " and within 330 days");
        }
        if (t.adults() < 1 || t.adults() > 6) problems.add("adults must be 1 to 6");
        return problems;
    }

    /** R1 is the requested order. R2 is the reverse order, when the traveller allows reordering. */
    public List<Route> routes(TripRequest t) {
        List<Route> routes = new ArrayList<>();
        routes.add(route("R1", t, t.stops()));
        if (t.allowReorder() && t.stops().size() > 1) {
            routes.add(route("R2", t, t.stops().reversed()));
        }
        return routes;
    }

    private Route route(String id, TripRequest t, List<Stop> order) {
        List<Leg> legs = new ArrayList<>();
        String from = t.origin().toUpperCase();
        LocalDate date = t.startDate();
        int n = 1;
        for (Stop s : order) {
            legs.add(new Leg(n++, from, s.airport().toUpperCase(), date));
            from = s.airport().toUpperCase();
            date = date.plusDays(s.nights());
        }
        legs.add(new Leg(n, from, t.origin().toUpperCase(), date));
        return new Route(id, order.stream().map(s -> s.airport().toUpperCase()).toList(), legs);
    }

    /** Home market first, then the country of each stop. One desk (sub-agent) per market. */
    public List<Market> markets(TripRequest t, int max) {
        Map<String, Market> markets = new LinkedHashMap<>();
        List<String> codes = new ArrayList<>(List.of(t.origin()));
        t.stops().forEach(s -> codes.add(s.airport()));
        for (String code : codes) {
            Airport a = airports.get(code);
            markets.putIfAbsent(a.country(), new Market(a.country(), a.currency()));
        }
        return markets.values().stream().limit(max).toList();
    }
}
