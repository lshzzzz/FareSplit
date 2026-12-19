package dev.faresplit.exec;

import java.util.List;
import java.util.Map;

/** Runs a skill script somewhere isolated and returns its stdout. One runner per sub-agent. */
public interface ScriptRunner extends AutoCloseable {

    String id();

    String run(String script, List<String> args, Map<String, String> env);

    @Override
    void close();

    interface Factory {
        ScriptRunner open(String label);
    }
}
