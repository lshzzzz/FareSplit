package dev.faresplit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faresplit.agent.GroundingGuard;
import org.junit.jupiter.api.Test;

class GroundingGuardTest {

    static final String FACTS = "O1 | total SGD 812.40 | saves SGD 301.10 (27.0%) vs baseline\nO3 | total SGD 1,113.50";

    @Test
    void acceptsExactAndRoundedFacts() {
        assertThat(GroundingGuard.ungroundedNumbers("Option O1 costs SGD 812.40, about 27% less (SGD 301 saved) for 3 tickets.", FACTS)).isEmpty();
        assertThat(GroundingGuard.ungroundedNumbers("The baseline is SGD 1113.50.", FACTS)).isEmpty();
    }

    @Test
    void flagsInventedNumbers() {
        assertThat(GroundingGuard.ungroundedNumbers("You save SGD 350.00, roughly 31%.", FACTS)).containsExactly("350.00", "31");
    }
}
