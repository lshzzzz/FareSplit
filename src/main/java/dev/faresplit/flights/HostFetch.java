package dev.faresplit.flights;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Fetches live data from this app when sandboxes have no open internet (faresplit.fetch=host).
 * The raw response is handed to the skill script in the sandbox, which still does the parsing.
 */
public final class HostFetch {

    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    private HostFetch() {}

    public static String url(String base, Map<String, String> query) {
        return base + "?" + query.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    public static byte[] get(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(45)).GET().build();
            HttpResponse<byte[]> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return response.body(); // an API error arrives as JSON with an "error" field; the script reports it
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("fetch interrupted", e);
        } catch (Exception e) {
            // never include the URL: it carries the API key
            throw new IllegalStateException("fetch failed: " + e.getClass().getSimpleName(), e);
        }
    }
}
