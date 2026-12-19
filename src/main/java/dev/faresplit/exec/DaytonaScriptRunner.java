package dev.faresplit.exec;

import dev.faresplit.skills.SkillRegistry;
import io.daytona.sdk.Daytona;
import io.daytona.sdk.Sandbox;
import io.daytona.sdk.model.CreateSandboxFromSnapshotParams;
import io.daytona.sdk.model.ExecuteResponse;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** One Daytona sandbox per sub-agent: its own machine, deleted when the agent is done. */
public class DaytonaScriptRunner implements ScriptRunner {

    private final Sandbox sandbox;

    public DaytonaScriptRunner(Daytona daytona, SkillRegistry skills, String label) {
        CreateSandboxFromSnapshotParams params = new CreateSandboxFromSnapshotParams();
        params.setLabels(Map.of("app", "faresplit", "desk", label));
        params.setAutoStopInterval(15); // minutes: a leaked sandbox stops itself
        this.sandbox = daytona.create(params);
        skills.scripts().forEach((name, bytes) -> sandbox.fs.uploadFile(bytes, name));
    }

    @Override
    public String id() {
        return "daytona:" + sandbox.getId();
    }

    @Override
    public String run(String script, List<String> args, Map<String, String> env) {
        String command = "python3 " + script + " "
                + args.stream().map(DaytonaScriptRunner::quote).collect(Collectors.joining(" "));
        ExecuteResponse r = sandbox.process.executeCommand(command, null, env, 90);
        if (r.getExitCode() != null && r.getExitCode() != 0) {
            throw new IllegalStateException("script exit " + r.getExitCode() + ": " + r.getResult());
        }
        return r.getResult();
    }

    @Override
    public String putFile(String name, byte[] content) {
        sandbox.fs.uploadFile(content, name);
        return name;
    }

    @Override
    public void close() {
        try {
            sandbox.delete();
        } catch (Exception ignored) {
            // auto-stop cleans up if delete fails
        }
    }

    static String quote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}
