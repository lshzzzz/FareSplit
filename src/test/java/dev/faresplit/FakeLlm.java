package dev.faresplit;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A tiny OpenAI-compatible server whose replies are scripted by the test. No network, no account. */
class FakeLlm {

    record Turn(String system, String user, String lastUser, int toolResults, String body) {}

    static final JsonMapper JSON = JsonMapper.builder().build();
    final List<Turn> turns = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private final AtomicInteger ids = new AtomicInteger();

    FakeLlm(Function<Turn, String> script) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode messages = JSON.readTree(body).path("messages");
            String system = "", user = "", lastUser = "";
            int tools = 0;
            for (JsonNode m : messages) {
                String role = m.path("role").asString();
                String content = m.path("content").isString() ? m.path("content").asString() : m.path("content").toString();
                if (role.equals("system")) system = content;
                if (role.equals("user")) { if (user.isEmpty()) user = content; lastUser = content; }
                if (role.equals("tool")) tools++;
            }
            Turn turn = new Turn(system, user, lastUser, tools, body);
            turns.add(turn);
            String message = script.apply(turn);
            boolean toolCall = message.contains("\"tool_calls\"");
            byte[] json = ("{\"id\":\"c" + ids.incrementAndGet() + "\",\"object\":\"chat.completion\",\"created\":1,"
                    + "\"model\":\"fake\",\"choices\":[{\"index\":0,\"message\":" + message + ",\"finish_reason\":\""
                    + (toolCall ? "tool_calls" : "stop") + "\"}],"
                    + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    void stop() {
        server.stop(0);
    }

    static String say(String text) {
        return "{\"role\":\"assistant\",\"content\":" + JSON.writeValueAsString(text) + "}";
    }

    static String call(String tool, String argsJson) {
        return "{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_" + System.nanoTime()
                + "\",\"type\":\"function\",\"function\":{\"name\":\"" + tool + "\",\"arguments\":"
                + JSON.writeValueAsString(argsJson) + "}}]}";
    }
}
