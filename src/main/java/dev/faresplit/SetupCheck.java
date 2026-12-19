package dev.faresplit;

import dev.faresplit.exec.ScriptRunner;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Run with: ./mvnw spring-boot:run -Dspring-boot.run.profiles=check */
@Component
@Profile("check")
public class SetupCheck implements CommandLineRunner {

    private final FareSplitProperties props;
    private final ScriptRunner.Factory runners;
    private final ChatModel chat;

    private final dev.faresplit.agent.AgentLoop loop;

    public SetupCheck(FareSplitProperties props, ScriptRunner.Factory runners, ChatModel chat,
            dev.faresplit.agent.AgentLoop loop) {
        this.loop = loop;
        this.props = props;
        this.runners = runners;
        this.chat = chat;
    }

    @Override
    public void run(String... args) {
        boolean ok = true;
        System.out.println("\n1/3 Skill runner (" + (props.useDaytona() ? "Daytona sandbox" : "local python3") + ") ...");
        try (ScriptRunner runner = runners.open("check")) {
            String out = runner.run("fx_rates.py", List.of("--base", "SGD", "--sample"), Map.of());
            System.out.println("    OK: " + runner.id() + " ran a skill script (" + out.length() + " bytes back)");
            if (!props.sampleData()) {
                java.time.LocalDate date = java.time.LocalDate.now().plusDays(30);
                List<String> searchArgs = new java.util.ArrayList<>(List.of("--mode", "oneway", "--legs",
                        "[{\"from\":\"SIN\",\"to\":\"KUL\",\"date\":\"" + date + "\"}]", "--gl", "sg", "--currency", "SGD"));
                Map<String, String> searchEnv = Map.of("SERPAPI_KEY", props.serpapiKey());
                if (props.fetchOnHost()) { // the app fetches, the runner only parses
                    Map<String, String> q = new java.util.LinkedHashMap<>();
                    q.put("engine", "google_flights"); q.put("hl", "en"); q.put("gl", "sg"); q.put("currency", "SGD");
                    q.put("adults", "1"); q.put("api_key", props.serpapiKey()); q.put("type", "2");
                    q.put("departure_id", "SIN"); q.put("arrival_id", "KUL"); q.put("outbound_date", date.toString());
                    byte[] response = dev.faresplit.flights.HostFetch.get(dev.faresplit.flights.HostFetch.url("https://serpapi.com/search.json", q));
                    searchArgs.addAll(List.of("--response-file", runner.putFile("serp-check.json", response)));
                    searchEnv = Map.of();
                }
                String live = runner.run("search_flights.py", searchArgs, searchEnv);
                boolean good = live.contains("\"error\": null") && !live.contains("\"options\": []");
                ok &= good;
                System.out.println("2/3 Flight API " + (props.fetchOnHost() ? "fetched by the app, parsed in that runner: " : "from that runner: ") + (good ? "OK, live fares returned (1 search used)"
                        : "FAILED: " + live.substring(0, Math.min(300, live.length()))));
            } else {
                System.out.println("2/3 Flight API: SERPAPI_KEY is blank, so the app will use SAMPLE data.");
            }
        } catch (Exception e) {
            ok = false;
            System.out.println("    FAILED: " + Orchestrator.rootMessage(e));
        }
        System.out.println("3/3 LLM: sending one message ...");
        try {
            System.out.println("    OK: " + chat.call("Reply with the single word: ready").strip());
        } catch (Exception e) {
            ok = false;
            System.out.println("    FAILED: " + Orchestrator.rootMessage(e));
        }
        if (props.deskLlmConfigured()) {
            System.out.println("Extra: desk model " + loop.deskModelName() + " (NOSANA_* settings): sending one message ...");
            try {
                System.out.println("    OK: " + loop.deskModel().call("Reply with the single word: ready").strip());
            } catch (Exception e) {
                ok = false;
                System.out.println("    FAILED: " + Orchestrator.rootMessage(e));
            }
        } else {
            System.out.println("Extra: no desk model set (NOSANA_API_KEY / NOSANA_MODEL blank), so desks use the main LLM.");
        }
        System.out.println(ok ? "\nAll set.\n" : "\nFix the failures above (see README troubleshooting).\n");
        System.exit(ok ? 0 : 1);
    }
}
