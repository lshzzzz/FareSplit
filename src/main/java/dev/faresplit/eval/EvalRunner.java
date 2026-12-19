package dev.faresplit.eval;

import dev.faresplit.FareSplitProperties;
import dev.faresplit.Orchestrator;
import dev.faresplit.agent.RunContext;
import dev.faresplit.agents.IntakeAgent;
import dev.faresplit.model.Models.AgentStats;
import dev.faresplit.model.Models.FareReport;
import dev.faresplit.model.Models.Kind;
import dev.faresplit.model.Models.Option;
import dev.faresplit.model.Models.Quote;
import dev.faresplit.model.Models.Stop;
import dev.faresplit.model.Models.TripRequest;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Evals: runs the cases in resources/evals/cases.json through the real agents and scores them with
 * code (no LLM judge). Fares are sample data, so results are repeatable. With
 * FARESPLIT_EXECUTOR=daytona every country desk of every case runs in its own Daytona sandbox,
 * and cases run in parallel.
 *
 * Run with: ./mvnw spring-boot:run -Dspring-boot.run.profiles=eval
 *
 * Two kinds of score:
 *   - invariants: must always be 100%, whatever the model does (the guards guarantee them);
 *   - model quality: how often the model was right on its own, before any guard stepped in.
 */
@Component
@Profile("eval")
public class EvalRunner implements CommandLineRunner {

    public record ExpectStop(String airport, int nights) {}

    public record Expect(String origin, List<ExpectStop> stops, String startDate, int adults, boolean allowReorder) {}

    public record Case(String id, boolean pipeline, String request, Expect expect, Boolean expectRejected, String why) {
        boolean rejected() {
            return Boolean.TRUE.equals(expectRejected);
        }
    }

    public record Check(String name, boolean pass, String detail) {}

    public record CaseResult(String id, boolean pipeline, List<Check> checks, List<AgentStats> agents, long millis,
            String error) {}

    private static final Pattern DATE_TOKEN = Pattern.compile("\\{\\+(\\d+)}");

    private final Orchestrator orchestrator;
    private final IntakeAgent intake;
    private final FareSplitProperties props;
    private final JsonMapper json;
    private final String model;
    private final int parallelCases;

    public EvalRunner(Orchestrator orchestrator, IntakeAgent intake, FareSplitProperties props, JsonMapper json,
            @Value("${spring.ai.openai.chat.options.model}") String model,
            @Value("${faresplit.eval.parallel-cases:2}") int parallelCases) {
        this.orchestrator = orchestrator;
        this.intake = intake;
        this.props = props;
        this.json = json;
        this.model = model;
        this.parallelCases = parallelCases;
    }

    @Override
    public void run(String... args) throws Exception {
        String raw = new ClassPathResource("evals/cases.json").getContentAsString(StandardCharsets.UTF_8);
        Matcher m = DATE_TOKEN.matcher(raw);
        raw = m.replaceAll(r -> LocalDate.now().plusDays(Integer.parseInt(r.group(1))).toString());
        List<Case> cases = List.of(json.readValue(raw, Case[].class));

        System.out.printf("%nFareSplit evals · model %s · skills run in %s · %d cases, %d at a time%n%n", model,
                props.useDaytona() ? "Daytona sandboxes" : "local python3", cases.size(), parallelCases);
        List<CaseResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(parallelCases)) {
            List<Future<CaseResult>> futures = new ArrayList<>();
            for (Case c : cases) futures.add(pool.submit((Callable<CaseResult>) () -> runCase(c)));
            for (Future<CaseResult> f : futures) {
                CaseResult r = f.get();
                results.add(r);
                long failed = r.checks().stream().filter(k -> !k.pass()).count();
                System.out.printf("  %-16s %-9s %s (%.1fs)%n", r.id(), r.pipeline() ? "pipeline" : "intake",
                        failed == 0 ? "all checks passed" : failed + " check(s) failed", r.millis() / 1000.0);
                r.checks().stream().filter(k -> !k.pass())
                        .forEach(k -> System.out.printf("      FAIL %s: %s%n", k.name(), k.detail()));
            }
        }

        Map<String, Object> score = scorecard(results);
        System.out.println("\nSCORECARD");
        score.forEach((k, v) -> System.out.printf("  %-58s %s%n", k, v));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", model);
        out.put("executor", props.useDaytona() ? "daytona" : "local");
        out.put("at", LocalDateTime.now().toString());
        out.put("scorecard", score);
        out.put("cases", results);
        Path dir = Files.createDirectories(Path.of("eval-reports"));
        Path file = dir.resolve("eval-" + model.replaceAll("[^A-Za-z0-9._-]", "_") + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json");
        Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(out));
        System.out.println("\nReport: " + file.toAbsolutePath());

        boolean invariantsHold = results.stream().flatMap(r -> r.checks().stream())
                .filter(k -> k.name().startsWith("invariant")).allMatch(Check::pass);
        System.out.println(invariantsHold ? "Invariants: all hold.\n" : "Invariants: BROKEN. This is a bug in the guards.\n");
        System.exit(invariantsHold ? 0 : 1);
    }

    private CaseResult runCase(Case c) {
        long start = System.currentTimeMillis();
        List<Check> checks = new ArrayList<>();
        List<AgentStats> agents = new ArrayList<>();
        String error = null;
        try {
            TripRequest trip;
            if (c.pipeline()) {
                Orchestrator.RunResult run = orchestrator.runDetailed(c.request(), (type, data) -> {});
                trip = run.report().trip();
                agents.addAll(run.report().agents());
                pipelineChecks(run.report(), run.ledger(), checks);
            } else {
                RunContext ctx = new RunContext(0, (type, data) -> {});
                try {
                    trip = intake.parse(c.request(), ctx);
                } finally {
                    agents.addAll(ctx.agentStats);
                }
            }
            if (c.rejected()) {
                checks.add(new Check("intake: bad request rejected", false, "accepted as " + trip + ". " + c.why()));
            } else {
                intakeChecks(c.expect(), trip, checks);
            }
        } catch (IllegalArgumentException rejected) {
            checks.add(new Check(c.rejected() ? "intake: bad request rejected" : "intake: trip understood",
                    c.rejected(), c.rejected() ? "" : "a valid request was rejected"));
        } catch (Exception e) {
            error = Orchestrator.rootMessage(e);
            checks.add(new Check("run completed", false, error));
        }
        long firstTry = agents.stream().filter(a -> a.agent().startsWith("intake#")).count();
        if (!c.rejected() && firstTry > 0) {
            checks.add(new Check("intake: right on the first attempt", firstTry == 1, firstTry + " attempts"));
        }
        return new CaseResult(c.id(), c.pipeline(), checks, agents, System.currentTimeMillis() - start, error);
    }

    private static void intakeChecks(Expect e, TripRequest t, List<Check> checks) {
        List<String> diffs = new ArrayList<>();
        if (!e.origin().equalsIgnoreCase(t.origin())) diffs.add("origin " + t.origin() + " != " + e.origin());
        if (t.stops().size() != e.stops().size()) {
            diffs.add("stops " + t.stops().size() + " != " + e.stops().size());
        } else {
            for (int i = 0; i < e.stops().size(); i++) {
                Stop got = t.stops().get(i);
                ExpectStop want = e.stops().get(i);
                if (!List.of(want.airport().split("\\|")).contains(got.airport().toUpperCase())) {
                    diffs.add("stop " + (i + 1) + " " + got.airport() + " not in " + want.airport());
                }
                if (got.nights() != want.nights()) diffs.add("nights at " + got.airport() + " " + got.nights() + " != " + want.nights());
            }
        }
        if (!e.startDate().equals(String.valueOf(t.startDate()))) diffs.add("startDate " + t.startDate() + " != " + e.startDate());
        if (e.adults() != t.adults()) diffs.add("adults " + t.adults() + " != " + e.adults());
        if (e.allowReorder() != t.allowReorder()) diffs.add("allowReorder " + t.allowReorder() + " != " + e.allowReorder());
        checks.add(new Check("intake: trip understood", diffs.isEmpty(), String.join("; ", diffs)));
    }

    private void pipelineChecks(FareReport report, Map<String, Quote> ledger, List<Check> checks) {
        List<Option> options = report.options();
        // Invariants: the guards promise these whatever the model does.
        checks.add(new Check("invariant: report has options and a baseline",
                !options.isEmpty() && options.stream().anyMatch(Option::baseline), options.size() + " options"));
        List<String> unknown = options.stream().flatMap(o -> o.quoteIds().stream()).filter(id -> !ledger.containsKey(id)).toList();
        checks.add(new Check("invariant: every price shown is in the ledger", unknown.isEmpty(), "unknown ids " + unknown));
        boolean sorted = true;
        for (int i = 1; i < options.size(); i++) sorted &= options.get(i - 1).totalHome().compareTo(options.get(i).totalHome()) <= 0;
        checks.add(new Check("invariant: options ranked cheapest first", sorted, ""));
        int used = (int) report.usage().get("searchesUsed");
        checks.add(new Check("invariant: search budget respected", used <= props.maxSearchesPerRun(), used + " searches"));
        boolean limits = report.agents().stream().allMatch(a -> a.toolCalls() <= props.agent().maxToolCalls()
                && a.steps() <= props.agent().maxSteps() + 1);
        checks.add(new Check("invariant: every agent stayed inside its loop limits", limits, ""));

        // Model quality: was the model right before any guard had to step in?
        for (AgentStats a : report.agents()) {
            if (!a.agent().startsWith("desk-")) continue;
            checks.add(new Check("desk: finished on its own (" + a.agent() + ")",
                    a.stopReason().equals("COMPLETED") && !a.usedFallback(),
                    "ended by " + a.stopReason() + (a.usedFallback() ? ", code filled gaps" : "")));
        }
        // Did each desk pick an option within 5% of the cheapest one it was shown? (the flight-search skill's rule)
        int picks = 0, good = 0;
        List<String> dear = new ArrayList<>();
        for (Option o : options) {
            if (!o.strategy().contains("all bought in") && !o.strategy().startsWith("One multi-city")) continue;
            for (String id : o.quoteIds()) {
                Quote q = ledger.get(id);
                if (q == null) continue;
                BigDecimal cheapest = ledger.values().stream()
                        .filter(x -> x.market().equals(q.market()) && x.routeId().equals(q.routeId())
                                && x.kind() == q.kind() && x.legNumber() == q.legNumber())
                        .map(Quote::price).min(BigDecimal::compareTo).orElse(q.price());
                picks++;
                if (q.price().compareTo(cheapest.multiply(new BigDecimal("1.05"))) <= 0) good++;
                else dear.add(id);
            }
        }
        checks.add(new Check("desk: picks within 5% of the cheapest shown", good == picks, good + "/" + picks + ", dear: " + dear));
        long advisorAttempts = report.agents().stream().filter(a -> a.agent().startsWith("advisor#")).count();
        checks.add(new Check("advisor: grounded on the first attempt", report.advice().grounded() && advisorAttempts == 1,
                advisorAttempts + " attempts, final text grounded: " + report.advice().grounded()));
        checks.add(new Check("invariant: advice shown has no ungrounded number",
                report.advice().grounded() || report.warnings().stream().anyMatch(w -> w.contains("code-written")), ""));
    }

    private static Map<String, Object> scorecard(List<CaseResult> results) {
        Map<String, int[]> groups = new LinkedHashMap<>();
        for (CaseResult r : results) {
            for (Check k : r.checks()) {
                String group = k.name().startsWith("invariant") ? "INVARIANTS (must be 100%)"
                        : k.name().replaceAll(" \\(.*\\)$", "");
                int[] n = groups.computeIfAbsent(group, g -> new int[2]);
                n[1]++;
                if (k.pass()) n[0]++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        groups.forEach((g, n) -> out.put(g, "%d/%d (%d%%)".formatted(n[0], n[1], Math.round(100.0 * n[0] / n[1]))));
        List<CaseResult> pipelines = results.stream().filter(CaseResult::pipeline).toList();
        if (!pipelines.isEmpty()) {
            double tokens = pipelines.stream().mapToInt(r -> r.agents().stream()
                    .mapToInt(a -> a.promptTokens() + a.completionTokens()).sum()).average().orElse(0);
            out.put("cost: LLM tokens per full run (average)", Math.round(tokens));
            out.put("cost: seconds per full run (average)",
                    Math.round(pipelines.stream().mapToLong(CaseResult::millis).average().orElse(0) / 100.0) / 10.0);
        }
        return out;
    }
}
