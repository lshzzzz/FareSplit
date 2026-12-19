package dev.faresplit.flights;

import dev.faresplit.agent.RunContext;
import dev.faresplit.flights.FxService.Rates;
import dev.faresplit.model.Models.DeskPick;
import dev.faresplit.model.Models.Market;
import dev.faresplit.model.Models.Option;
import dev.faresplit.model.Models.Quote;
import dev.faresplit.model.Models.Route;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** All arithmetic is here, in code. No model ever adds, converts or compares prices. */
@Component
public class FareCalculator {

    private record Draft(String strategy, Route route, String payIn, BigDecimal total, List<Quote> quotes, boolean baseline) {}

    public List<Option> build(RunContext ctx, List<Route> routes, List<Market> markets,
            Map<Market, List<DeskPick>> picksByMarket, Rates fx) {
        List<Draft> drafts = new ArrayList<>();
        Market home = markets.get(0);
        for (Route route : routes) {
            List<List<Quote>> perLeg = new ArrayList<>();
            route.legs().forEach(l -> perLeg.add(new ArrayList<>()));
            for (Market market : markets) {
                DeskPick pick = picksByMarket.getOrDefault(market, List.of()).stream()
                        .filter(p -> p.routeId().equals(route.id())).findFirst().orElse(null);
                if (pick == null) continue;
                Quote mc = pick.multiCityQuoteId() == null ? null : ctx.ledger.get(pick.multiCityQuoteId());
                if (mc != null) {
                    drafts.add(new Draft("One multi-city ticket, bought in " + market.code(), route, mc.currency(),
                            fx.toHome(mc.price(), mc.currency()), List.of(mc),
                            market.equals(home) && route.id().equals("R1")));
                }
                List<Quote> legs = pick.oneWayQuoteIds().stream().map(id -> id == null ? null : ctx.ledger.get(id)).toList();
                for (int i = 0; i < legs.size(); i++) {
                    if (legs.get(i) != null) perLeg.get(i).add(legs.get(i));
                }
                if (legs.stream().noneMatch(q -> q == null)) {
                    drafts.add(new Draft("Separate one-way tickets, all bought in " + market.code(), route,
                            legs.get(0).currency(), sum(legs, fx), legs, false));
                }
            }
            // Cross-market mix: each leg from whichever country sells it cheapest after conversion and card fee.
            if (markets.size() > 1 && perLeg.stream().noneMatch(List::isEmpty)) {
                List<Quote> best = perLeg.stream()
                        .map(qs -> qs.stream().min(Comparator.comparing((Quote q) -> fx.toHome(q.price(), q.currency()))).get())
                        .toList();
                Set<String> currencies = new LinkedHashSet<>();
                best.forEach(q -> currencies.add(q.currency()));
                if (best.stream().map(Quote::market).distinct().count() > 1) {
                    drafts.add(new Draft("Separate one-way tickets, each leg from its cheapest country", route,
                            String.join("+", currencies), sum(best, fx), best, false));
                }
            }
        }
        drafts.sort(Comparator.comparing(Draft::total));
        BigDecimal baseline = drafts.stream().filter(Draft::baseline).map(Draft::total).findFirst().orElse(null);
        if (baseline == null) ctx.warnings.add("No baseline: the home market returned no multi-city price for the requested order.");

        List<Option> options = new ArrayList<>();
        int n = 1;
        for (Draft d : drafts) {
            BigDecimal saving = baseline == null ? null : baseline.subtract(d.total());
            BigDecimal pct = baseline == null || baseline.signum() == 0 ? null
                    : saving.multiply(BigDecimal.valueOf(100)).divide(baseline, 1, RoundingMode.HALF_UP);
            options.add(new Option("O" + n++, d.strategy(), d.route().id(), d.route().path(), d.payIn(), d.total(),
                    saving, pct, d.quotes().stream().map(Quote::id).toList(),
                    d.quotes().stream().map(q -> describe(q, d.route(), fx)).toList(), d.baseline()));
        }
        return options;
    }

    private static BigDecimal sum(List<Quote> quotes, Rates fx) {
        return quotes.stream().map(q -> fx.toHome(q.price(), q.currency())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String describe(Quote q, Route route, Rates fx) {
        String what = q.legNumber() == 0 ? route.path()
                : route.legs().get(q.legNumber() - 1).from() + "→" + route.legs().get(q.legNumber() - 1).to();
        return "%s: %s %s bought in %s (= %s %s) · %s, %s, departs %s [%s]".formatted(what, q.currency(),
                q.price().toPlainString(), q.market().code(), fx.base(), fx.toHome(q.price(), q.currency()).toPlainString(),
                q.airlines(), q.stops() == 0 ? "nonstop" : q.stops() + " stop(s)", q.depart(), q.id());
    }
}
