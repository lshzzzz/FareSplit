package dev.faresplit.agent;

import dev.faresplit.FareSplitProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * The one agent loop every agent in the app runs through. It owns the tool-calling cycle itself
 * (instead of handing it to the framework) so that every turn passes these controls:
 *
 * <ul>
 *   <li>step, tool-call, token and wall-clock budgets;
 *   <li>duplicate-call detection: a repeated call gets the cached result, a third repeat ends the loop;
 *   <li>context compaction: only the newest tool results stay in the prompt in full;
 *   <li>tool results are capped in size before they enter the context;
 *   <li>a forced final answer without tools when a budget runs out.
 * </ul>
 */
@Component
public class AgentLoop {

    public enum StopReason { COMPLETED, MAX_STEPS, MAX_TOOL_CALLS, TOKEN_BUDGET, TIMEOUT, REPEATED_CALLS, ERROR }

    public record Spec(String name, String system, String user, List<Object> tools) {}

    public record Result(String text, StopReason reason, int steps, int toolCalls, int promptTokens,
            int completionTokens) {}

    private static final String FINALIZE =
            "Stop calling tools. Give your final answer now, in the required format, using only what you already have.";

    private final ChatModel mainModel;
    private final ChatModel deskModel;
    private final String mainModelName;
    private final String deskModelName;
    private final FareSplitProperties.Agent limits;

    public AgentLoop(ChatModel chatModel, FareSplitProperties props,
            @org.springframework.beans.factory.annotation.Value("${spring.ai.openai.chat.options.model:default}") String mainModelName) {
        this.mainModel = chatModel;
        this.mainModelName = mainModelName;
        this.limits = props.agent();
        if (props.deskLlmConfigured()) {
            var d = props.deskLlm();
            this.deskModel = org.springframework.ai.openai.OpenAiChatModel.builder()
                    .options(org.springframework.ai.openai.OpenAiChatOptions.builder()
                            .baseUrl(d.baseUrl()).apiKey(d.apiKey()).model(d.model()).temperature(0.0).build())
                    .build();
            this.deskModelName = d.model();
        } else {
            this.deskModel = chatModel;
            this.deskModelName = mainModelName;
        }
    }

    /** Country desks ("desk-XX") use the desk model when one is configured; every other agent uses the main model. */
    private ChatModel modelFor(String agent) {
        return agent.startsWith("desk-") ? deskModel : mainModel;
    }

    public String mainModelName() {
        return mainModelName;
    }

    public String deskModelName() {
        return deskModelName;
    }

    public ChatModel deskModel() {
        return deskModel;
    }

    public Result run(Spec spec, RunContext ctx) {
        ChatModel chatModel = modelFor(spec.name());
        ToolCallback[] callbacks = spec.tools().isEmpty() ? new ToolCallback[0]
                : ToolCallbacks.from(spec.tools().toArray());
        Map<String, ToolCallback> byName = new HashMap<>();
        for (ToolCallback cb : callbacks) {
            byName.put(cb.getToolDefinition().name(), cb);
        }
        List<Message> messages = new ArrayList<>(List.of(new SystemMessage(spec.system()), new UserMessage(spec.user())));
        Map<String, String> seenResults = new HashMap<>();
        Map<String, Integer> seenCounts = new HashMap<>();
        Instant deadline = Instant.now().plus(limits.timeout());
        int steps = 0, toolCalls = 0, promptTokens = 0, completionTokens = 0;
        StopReason reason = StopReason.MAX_STEPS;

        try {
            loop:
            while (steps < limits.maxSteps()) {
                if (Instant.now().isAfter(deadline)) { reason = StopReason.TIMEOUT; break; }
                if (promptTokens + completionTokens >= limits.maxTokens()) { reason = StopReason.TOKEN_BUDGET; break; }
                if (toolCalls >= limits.maxToolCalls()) { reason = StopReason.MAX_TOOL_CALLS; break; }

                ChatResponse response = chatModel.call(new Prompt(compact(messages), options(chatModel, callbacks)));
                steps++;
                var usage = response.getMetadata().getUsage();
                promptTokens += orZero(usage.getPromptTokens());
                completionTokens += orZero(usage.getCompletionTokens());
                AssistantMessage reply = response.getResult().getOutput();
                if (!reply.hasToolCalls()) {
                    return new Result(reply.getText(), StopReason.COMPLETED, steps, toolCalls, promptTokens, completionTokens);
                }
                messages.add(reply);
                List<ToolResponse> results = new ArrayList<>();
                boolean stopAfterThisTurn = false;
                for (AssistantMessage.ToolCall call : reply.getToolCalls()) {
                    String signature = call.name() + normalise(call.arguments());
                    int count = seenCounts.merge(signature, 1, Integer::sum);
                    String output;
                    if (count >= 3) {
                        output = "LOOP_DETECTED: this exact call was already made twice. " + FINALIZE;
                        reason = StopReason.REPEATED_CALLS;
                        stopAfterThisTurn = true;
                    } else if (count == 2) {
                        output = "DUPLICATE_CALL: you already made this call. Same result: " + seenResults.get(signature);
                    } else if (toolCalls >= limits.maxToolCalls()) {
                        output = "TOOL_BUDGET_EXHAUSTED. " + FINALIZE;
                    } else {
                        toolCalls++;
                        ctx.log(spec.name(), "tool " + call.name() + " " + call.arguments());
                        output = execute(byName.get(call.name()), call);
                        seenResults.put(signature, output);
                    }
                    results.add(new ToolResponse(call.id(), call.name(), cap(output, limits.maxToolResultChars())));
                }
                messages.add(ToolResponseMessage.builder().responses(results).build());
                if (stopAfterThisTurn) break loop;
            }

            // A budget ran out: one last turn with no tools, so the agent can still report what it has.
            ctx.log(spec.name(), "stopped by loop control: " + reason + ", forcing a final answer");
            messages.add(new UserMessage(FINALIZE));
            ChatResponse last = chatModel.call(new Prompt(compact(messages), options(chatModel, new ToolCallback[0])));
            var usage = last.getMetadata().getUsage();
            promptTokens += orZero(usage.getPromptTokens());
            completionTokens += orZero(usage.getCompletionTokens());
            return new Result(last.getResult().getOutput().getText(), reason, steps + 1, toolCalls, promptTokens, completionTokens);
        } catch (Exception e) {
            ctx.log(spec.name(), "error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return new Result(null, StopReason.ERROR, steps, toolCalls, promptTokens, completionTokens);
        }
    }

    /** Starts from the model's configured defaults (model name etc.), so any provider's options class works. */
    private ToolCallingChatOptions options(ChatModel chatModel, ToolCallback[] callbacks) {
        ToolCallingChatOptions.Builder<?> builder = ((ToolCallingChatOptions) chatModel.getDefaultOptions()).mutate();
        builder.toolCallbacks(callbacks);
        builder.temperature(0.0);
        return builder.build();
    }

    private static String execute(ToolCallback callback, AssistantMessage.ToolCall call) {
        if (callback == null) {
            return "UNKNOWN_TOOL: " + call.name();
        }
        try {
            return callback.call(call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments());
        } catch (Exception e) {
            return "TOOL_ERROR: " + e.getMessage();
        }
    }

    /** Context-rot control: older tool results shrink to a stub; the newest stay in full. */
    List<Message> compact(List<Message> messages) {
        int toolMessages = (int) messages.stream().filter(m -> m instanceof ToolResponseMessage).count();
        int toShrink = toolMessages - limits.keepFullToolResults();
        if (toShrink <= 0) {
            return messages;
        }
        List<Message> out = new ArrayList<>(messages.size());
        for (Message m : messages) {
            if (m instanceof ToolResponseMessage t && toShrink-- > 0) {
                out.add(ToolResponseMessage.builder().responses(t.getResponses().stream()
                        .map(r -> new ToolResponse(r.id(), r.name(), cap(r.responseData(), 120) + " [older result compacted]"))
                        .toList()).build());
            } else {
                out.add(m);
            }
        }
        return out;
    }

    private static String normalise(String args) {
        return args == null ? "" : args.replaceAll("\\s+", "");
    }

    private static String cap(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static int orZero(Integer n) {
        return n == null ? 0 : n;
    }

    public static Duration elapsed(Instant start) {
        return Duration.between(start, Instant.now());
    }
}
