package dev.faresplit.exec;

import dev.faresplit.FareSplitProperties;
import dev.faresplit.skills.SkillRegistry;
import io.daytona.sdk.Daytona;
import io.daytona.sdk.DaytonaConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ExecConfiguration {

    @Bean
    ScriptRunner.Factory scriptRunnerFactory(FareSplitProperties props, SkillRegistry skills) {
        if (!props.useDaytona()) {
            return label -> new LocalScriptRunner(skills, label);
        }
        if (props.daytonaApiKey() == null || props.daytonaApiKey().isBlank()) {
            throw new IllegalStateException(
                    "DAYTONA_API_KEY is not set. Fill in .env, or set FARESPLIT_EXECUTOR=local to run without Daytona.");
        }
        Daytona daytona = new Daytona(new DaytonaConfig.Builder().apiKey(props.daytonaApiKey()).build());
        return label -> new DaytonaScriptRunner(daytona, skills, label);
    }
}
