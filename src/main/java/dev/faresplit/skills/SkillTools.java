package dev.faresplit.skills;

import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** Gives one agent access to a fixed set of skills. */
public class SkillTools {

    private final SkillRegistry registry;
    private final Set<String> allowed;

    public SkillTools(SkillRegistry registry, String... allowed) {
        this.registry = registry;
        this.allowed = Set.of(allowed);
    }

    @Tool(description = "Load the full instructions of a skill listed under 'Skills'. Call once per skill, before using it.")
    public String loadSkill(@ToolParam(description = "Skill name") String name) {
        if (!allowed.contains(name) || registry.get(name) == null) {
            return "UNKNOWN_SKILL. Available: " + allowed;
        }
        return registry.get(name).body();
    }
}
