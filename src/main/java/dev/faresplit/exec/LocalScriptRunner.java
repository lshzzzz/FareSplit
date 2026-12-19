package dev.faresplit.exec;

import dev.faresplit.skills.SkillRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Runs the same scripts with local python3. For development and offline tests; no isolation. */
public class LocalScriptRunner implements ScriptRunner {

    private static Path dir;
    private final String label;

    public LocalScriptRunner(SkillRegistry skills, String label) {
        this.label = label;
        synchronized (LocalScriptRunner.class) {
            if (dir == null) {
                try {
                    dir = Files.createTempDirectory("faresplit-skills");
                    for (var e : skills.scripts().entrySet()) {
                        Files.write(dir.resolve(e.getKey()), e.getValue());
                    }
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    @Override
    public String id() {
        return "local:" + label;
    }

    @Override
    public String run(String script, List<String> args, Map<String, String> env) {
        List<String> command = new ArrayList<>(List.of("python3", dir.resolve(script).toString()));
        command.addAll(args);
        try {
            ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
            pb.environment().putAll(env);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(90, TimeUnit.SECONDS) || p.exitValue() != 0) {
                p.destroyForcibly();
                throw new IllegalStateException("script failed: " + out);
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("python3 is required for faresplit.executor=local: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String putFile(String name, byte[] content) {
        try {
            Path file = dir.resolve(name);
            Files.write(file, content);
            return file.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {}
}
