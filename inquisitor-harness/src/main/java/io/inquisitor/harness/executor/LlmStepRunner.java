/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.inquisitor.harness.executor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.StepVerdict;
import io.inquisitor.harness.model.ToolCallRecord;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import io.inquisitor.harness.tool.TraceKeys;
import io.inquisitor.harness.tool.VerdictSubmissions;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.core.JacksonException;

/**
 * {@link StepRunner} backed by a Spring AI {@link ChatClient}.
 *
 * <p>Each step is sent as a user message scoped to the scenario's conversation id, so
 * the configured {@code MessageChatMemoryAdvisor} replays prior steps into context —
 * including their tool calls and tool responses, provided the memory advisor is ordered
 * inside the tool-calling loop (the starter does this).
 *
 * <p>How the step's verdict is obtained depends on the {@link VerdictStrategy}:
 * <ul>
 *   <li>{@link VerdictStrategy.StructuredOutput} (the default for the constructors
 *       without a strategy): the response is mapped straight onto {@link StepVerdict}
 *       via structured output.</li>
 *   <li>{@link VerdictStrategy.VerdictTool} (the starter's default): the step ends with a call to the
 *       {@link SubmitVerdictTool verdict tool}, added to each step's request. The last
 *       verdict submitted counts. If the model ends with plain text instead, it is parsed
 *       as a verdict if possible, otherwise the step is a synthetic FAIL.</li>
 * </ul>
 *
 * <p>A fresh tool-call ledger is threaded into every call through Spring AI's
 * {@code ToolContext}. When the registered tools are wrapped to record (only in the
 * evaluation context — see the starter's autoconfiguration), they append to that
 * ledger, which is then surfaced on the returned {@link StepRun}. In a normal run the
 * tools are not wrapped, so the ledger stays empty and there is zero overhead.
 *
 * <p>Each step also gets a fresh model-call counter, passed as an advisor parameter. When
 * the {@code ChatClient} has a {@link StepLoopLimitAdvisor} (the starter registers one),
 * a step that reaches the limit ends as a synthetic FAIL instead of looping until the
 * context fills up.
 *
 * <p>The {@link ChatClient} must be pre-configured with the harness system prompt
 * ({@link HarnessSystemPrompt#text}), a chat-memory advisor, and the tools the model
 * may call — see the starter's autoconfiguration.
 */
public class LlmStepRunner implements StepRunner {

    private final ChatClient chatClient;
    private final LlmStepRunnerCallback callback;
    private final VerdictStrategy strategy;
    private final ToolCallback verdictTool = ToolCallbacks.from(new SubmitVerdictTool())[0];

    /** Creates a standalone runner without lifecycle observation or narration. */
    public LlmStepRunner(ChatClient chatClient) {
        this(chatClient, LlmStepRunnerCallback.NO_OP);
    }

    public LlmStepRunner(ChatClient chatClient, LlmStepRunnerCallback callback) {
        this(chatClient, callback, VerdictStrategy.STRUCTURED_OUTPUT);
    }

    public LlmStepRunner(ChatClient chatClient, LlmStepRunnerCallback callback, VerdictStrategy strategy) {
        this.chatClient = chatClient;
        this.callback = callback;
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    @Override
    public StepRun run(StepRequest request) {
        callback.stepStarted(request);

        val ledger = Collections.synchronizedList(new ArrayList<ToolCallRecord>());
        val modelCalls = new AtomicInteger();
        val startedNanos = System.nanoTime();
        Resolved outcome;
        try {
            outcome = switch (strategy) {
                case VerdictStrategy.StructuredOutput structured ->
                        runWithStructuredOutput(request, ledger, modelCalls);
                case VerdictStrategy.VerdictTool tool -> runWithVerdictTool(request, ledger, modelCalls, tool);
            };
        } catch (StepLoopLimitExceededException e) {
            // The tool loop never produced a verdict. The conversation now ends with a tool
            // call that has no response; that is harmless, because a FAIL ends the scenario
            // and no later step reads this conversation.
            callback.stepLoopLimitReached(request, e.limit());
            outcome = Resolved.synthetic("The model made " + e.limit() + " model calls in this step "
                    + "without returning a verdict (limit inquisitor.harness.step.max-model-calls).", List.of());
        }
        val elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);

        val run = new StepRun(outcome.verdict(), List.copyOf(ledger), elapsed, outcome.synthetic());
        callback.stepCompleted(request, run);
        return run;
    }

    private Resolved runWithStructuredOutput(
            StepRequest request, List<ToolCallRecord> ledger, AtomicInteger modelCalls) {
        StepVerdict verdict;
        try {
            verdict = chatClient.prompt()
                    .user(request.userMessage())
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, request.conversationId())
                            .param(StepLoopLimitAdvisor.MODEL_CALLS, modelCalls))
                    .toolContext(Map.of(TraceKeys.LEDGER, ledger))
                    .call()
                    .entity(StepVerdict.class);
        } catch (JacksonException e) {
            // A flaky model can return an empty or malformed completion; the structured-output
            // converter then throws. Degrade to a FAIL at this step so the scenario keeps its
            // fail-fast semantics instead of aborting the whole run. Genuine transport errors
            // are not JacksonException and still propagate.
            callback.responseUnparseable(request, e);
            return Resolved.synthetic("The model returned an empty or unparseable response.", List.of());
        }
        return resolve(verdict);
    }

    private Resolved runWithVerdictTool(
            StepRequest request, List<ToolCallRecord> ledger, AtomicInteger modelCalls,
            VerdictStrategy.VerdictTool tool) {
        val submissions = new VerdictSubmissions();
        var spec = chatClient.prompt()
                .user(request.userMessage())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, request.conversationId())
                        .param(StepLoopLimitAdvisor.MODEL_CALLS, modelCalls))
                .toolContext(Map.of(TraceKeys.LEDGER, ledger, TraceKeys.VERDICTS, submissions))
                .toolCallbacks(verdictTool);
        if (tool.requestOptions() != null) {
            spec = spec.options(tool.requestOptions().get());
        }
        val response = spec.call().chatResponse();
        closeVerdictCall(tool.chatMemory(), request.conversationId());

        val submitted = submissions.last();
        if (submitted.isPresent()) {
            if (submissions.count() > 1) {
                callback.verdictSubmittedMoreThanOnce(request, submissions.count());
            }
            return resolve(submitted.get());
        }
        // The model ended the step with plain text instead of the verdict tool. Accept it if
        // it is a well-formed verdict, as in structured-output mode; otherwise FAIL the step.
        val text = text(response);
        try {
            if (!text.isBlank()) {
                return resolve(new BeanOutputConverter<>(StepVerdict.class).convert(text));
            }
            callback.responseUnparseable(request, new IllegalStateException(
                    "The model ended the step with an empty response instead of calling "
                            + SubmitVerdictTool.NAME + "."));
        } catch (RuntimeException e) {
            callback.responseUnparseable(request, e);
        }
        return Resolved.synthetic(
                "The model ended the step without calling " + SubmitVerdictTool.NAME + ".", List.of());
    }

    /**
     * Ends the conversation with a tool response when its last message is a tool call. The
     * verdict tool ends Spring AI's tool loop directly ({@code returnDirect}), so memory
     * holds the model's verdict call but no response to it; some OpenAI-compatible servers
     * reject a tool call without a response in the next step's request.
     */
    private static void closeVerdictCall(@Nullable ChatMemory memory, String conversationId) {
        if (memory == null) {
            return;
        }
        val messages = memory.get(conversationId);
        if (!messages.isEmpty() && messages.getLast() instanceof AssistantMessage assistant
                && assistant.hasToolCalls()) {
            val responses = assistant.getToolCalls().stream()
                    .map(call -> new ToolResponseMessage.ToolResponse(
                            call.id(), call.name(), SubmitVerdictTool.ACKNOWLEDGEMENT))
                    .toList();
            memory.add(conversationId, ToolResponseMessage.builder().responses(responses).build());
        }
    }

    private static String text(@Nullable ChatResponse response) {
        if (response == null || response.getResult() == null) {
            return "";
        }
        val text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static Resolved resolve(@Nullable StepVerdict verdict) {
        if (verdict == null) {
            return Resolved.synthetic("The model did not return a verdict.", List.of());
        }
        if (verdict.outcome() == null) {
            // The response parsed, but the model omitted (or nulled) the outcome. Treat it like
            // a missing verdict so callbacks and callers never see a null outcome.
            return Resolved.synthetic("The model returned a verdict without an outcome.", verdict.evidence());
        }
        return new Resolved(verdict, false);
    }

    private record Resolved(StepVerdict verdict, boolean synthetic) {

        static Resolved synthetic(String reasoning, List<String> evidence) {
            return new Resolved(new StepVerdict(Outcome.FAIL, reasoning, evidence), true);
        }
    }
}
