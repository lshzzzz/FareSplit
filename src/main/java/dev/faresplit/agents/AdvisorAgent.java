package dev.faresplit.agents;

import dev.faresplit.agent.AgentLoop;
import dev.faresplit.agent.GroundingGuard;
import dev.faresplit.agent.Json;
import dev.faresplit.agent.RunContext;
import dev.faresplit.model.Models.Advice;
import dev.faresplit.model.Models.AgentStats;
import dev.faresplit.model.Models.Option;
import dev.faresplit.skills.SkillRegistry;
import dev.faresplit.skills.SkillTools;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Agent 3: writes the recommendation. It sees a short fact sheet built by code, never the desks'
 * conversations. Its text is checked: the option it names must exist and every number must be on
 * the fact sheet. One retry with the exact problems, then a template written by code.
 */
@Component
public class AdvisorAgent {

    private static final String SYSTEM = """
            You advise a traveller on how to buy a multi-city trip. You are given a fact sheet of priced options.
            Skills (call loadSkill(name) to read one before you answer):
            %s
            Rules: recommend exactly one option id from the fact sheet. Use only numbers that appear on the fact sheet,
            copied exactly. Do not do arithmetic. Do not mention airlines, times or anything not on the fact sheet.
            If the saving is small (under 5%%) or negative, recommend the baseline and say why.
            Reply with JSON only, in exactly this shape:
            {"recommendedOptionId":"O1","headline":"one sentence","recommendation":"2-3 sentences","risks":["..",".."]}
            """;

    public record Draft(String recommendedOptionId, String headline, String recommendation, List<String> risks) {}

    private final AgentLoop loop;
    private final SkillRegistry skills;

    public AdvisorAgent(AgentLoop loop, SkillRegistry skills) {
        this.loop = loop;
        this.skills = skills;
    }

    public Advice advise(RunContext ctx, List<Option> options, String homeCurrency) {
        if (options.isEmpty()) {
            return new Advice("No prices were found for this trip.", "Try other dates or airports.", List.of(), true);
        }
        String facts = factSheet(options, homeCurrency);
        String feedback = "";
        for (int attempt = 1; attempt <= 2; attempt++) {
            var result = loop.run(new AgentLoop.Spec("advisor", SYSTEM.formatted(skills.index("ticketing-risks", "fx-normalize")),
                    facts + feedback, List.of(new SkillTools(skills, "ticketing-risks", "fx-normalize"))), ctx);
            ctx.agentStats.add(new AgentStats("advisor#" + attempt, result.reason().name(), result.steps(),
                    result.toolCalls(), result.promptTokens(), result.completionTokens(), false));
            Draft d = Json.parse(result.text(), Draft.class);
            String problem = check(d, options, facts);
            if (problem == null) {
                return new Advice(d.headline(), d.recommendation(), d.risks() == null ? List.of() : d.risks(), true);
            }
            ctx.log("advisor", "answer rejected by grounding check: " + problem);
            feedback = "\n\nYour previous answer was rejected: " + problem + ". Answer again and follow the rules.";
        }
        ctx.warnings.add("The advisor's text failed the grounding check twice; a code-written summary is shown instead.");
        return template(options, homeCurrency);
    }

    static String check(Draft d, List<Option> options, String facts) {
        if (d == null || d.headline() == null || d.recommendation() == null) return "the answer was not valid JSON in the required shape";
        if (options.stream().noneMatch(o -> o.id().equals(d.recommendedOptionId()))) {
            return "recommendedOptionId '" + d.recommendedOptionId() + "' is not on the fact sheet";
        }
        String text = d.headline() + " " + d.recommendation() + " " + (d.risks() == null ? "" : String.join(" ", d.risks()));
        List<String> bad = GroundingGuard.ungroundedNumbers(text, facts);
        return bad.isEmpty() ? null : "these numbers are not on the fact sheet: " + bad;
    }

    static String factSheet(List<Option> options, String home) {
        List<Option> shown = options.stream().filter(o -> o.baseline() || options.indexOf(o) < 5).toList();
        return "FACT SHEET (totals in " + home + ", card fee for foreign-currency payment already included)\n"
                + shown.stream().map(o -> "%s | %s | route %s | total %s %s | %s | pay in %s%s".formatted(o.id(),
                        o.strategy(), o.routePath(), home, o.totalHome().toPlainString(),
                        o.savingHome() == null ? "no baseline to compare"
                                : "saves %s %s (%s%%) vs baseline".formatted(home, o.savingHome().toPlainString(),
                                        o.savingPercent().toPlainString()),
                        o.payIn(), o.baseline() ? " | THIS IS THE BASELINE" : ""))
                        .collect(Collectors.joining("\n"));
    }

    static Advice template(List<Option> options, String home) {
        Option best = options.get(0);
        String saving = best.savingHome() == null || best.baseline() ? ""
                : " That is %s %s (%s%%) less than one multi-city ticket bought at home.".formatted(home,
                        best.savingHome().toPlainString(), best.savingPercent().toPlainString());
        return new Advice("Cheapest found: " + best.strategy() + ".",
                "Option %s costs %s %s in total.%s".formatted(best.id(), home, best.totalHome().toPlainString(), saving),
                List.of("Prices are a snapshot and can change before purchase.",
                        "Separate tickets are not protected if one flight is late or cancelled."), false);
    }
}
