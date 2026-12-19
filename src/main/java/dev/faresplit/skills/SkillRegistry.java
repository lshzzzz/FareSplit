package dev.faresplit.skills;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * Loads skills from classpath:/skills/NAME/SKILL.md. Agents only see the one-line index; the full
 * instructions enter an agent's context when it calls loadSkill (progressive disclosure).
 */
@Component
public class SkillRegistry {

    public record Skill(String name, String description, String body) {}

    private final Map<String, Skill> skills = new LinkedHashMap<>();
    private final Map<String, byte[]> scripts = new LinkedHashMap<>();

    public SkillRegistry() throws IOException {
        var resolver = new PathMatchingResourcePatternResolver();
        for (Resource r : resolver.getResources("classpath*:skills/*/SKILL.md")) {
            String text = r.getContentAsString(StandardCharsets.UTF_8);
            String[] parts = text.split("---", 3);
            String name = field(parts[1], "name");
            skills.put(name, new Skill(name, field(parts[1], "description"), parts[2].strip()));
        }
        for (Resource r : resolver.getResources("classpath*:skills/*/scripts/*.py")) {
            scripts.put(r.getFilename(), r.getContentAsByteArray());
        }
    }

    private static String field(String frontMatter, String key) {
        return frontMatter.lines().filter(l -> l.startsWith(key + ":")).findFirst()
                .map(l -> l.substring(key.length() + 1).strip())
                .orElseThrow(() -> new IllegalStateException("SKILL.md is missing '" + key + "'"));
    }

    /** One line per skill. This is all an agent's system prompt carries. */
    public String index(String... names) {
        return java.util.Arrays.stream(names).map(skills::get)
                .map(s -> "- " + s.name() + ": " + s.description()).collect(Collectors.joining("\n"));
    }

    public Skill get(String name) {
        return skills.get(name);
    }

    public Map<String, byte[]> scripts() {
        return scripts;
    }
}
