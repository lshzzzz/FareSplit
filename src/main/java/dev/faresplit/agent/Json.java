package dev.faresplit.agent;

import tools.jackson.databind.json.JsonMapper;

/** Parses an agent's final answer as JSON. Returns null instead of throwing: callers must have a fallback. */
public final class Json {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {}

    public static <T> T parse(String text, Class<T> type) {
        if (text == null) return null;
        int start = text.indexOf('{'), end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return MAPPER.readValue(text.substring(start, end + 1), type);
        } catch (Exception e) {
            return null;
        }
    }
}
