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

package io.inquisitor.harness.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;

import io.inquisitor.harness.executor.HarnessSystemPrompt;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.LlmStepRunnerCallback;
import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Verdict modes ({@code inquisitor.harness.verdict.mode}, {@code tool} by default) against a scripted model. */
class VerdictToolModeTest {

    private static final Scenario SCENARIO = new Scenario("Scenario", "", List.of(
            new Step(1, "Read", "Read the balance"),
            new Step(2, "Read again", "Read the balance again")), null);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(InquisitorHarnessAutoConfiguration.class))
            .withBean("probeTool", ToolCallback.class, () -> FunctionToolCallback
                    .builder("probe", (Function<Probe, String>) ignored -> "{\"balance\": 750}")
                    .inputType(Probe.class).build());

    @Test
    void defaultsToToolMode() {
        val model = new ScriptedChatModel(verdict("PASS", "ok", null));
        runner.withBean(ChatModel.class, () -> model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(run.synthetic()).isFalse();
            assertThat(model.systemPrompts.getFirst()).isEqualTo(HarnessSystemPrompt.TOOL_MODE_TEXT);
            assertThat(model.toolNames.getFirst()).contains(SubmitVerdictTool.NAME);
        });
    }

    @Test
    void structuredOutputModeUsesTheStandardPrompt() {
        val model = new ScriptedChatModel(text("{\"outcome\":\"PASS\",\"reasoning\":\"ok\",\"evidence\":[]}"));
        structured(model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(model.systemPrompts.getFirst()).isEqualTo(HarnessSystemPrompt.TEXT);
            assertThat(model.toolNames.getFirst()).doesNotContain(SubmitVerdictTool.NAME);
        });
    }

    @Test
    void toolCallThenVerdictToolEndsTheStepWithThatVerdict() {
        val model = new ScriptedChatModel(
                toolCall("probe", "{\"query\":\"balance\"}"),
                verdict("PASS", "balance is 750", "GET /balance -> 750"));
        tool(model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(run.verdict().reasoning()).isEqualTo("balance is 750");
            assertThat(run.verdict().evidence()).containsExactly("GET /balance -> 750");
            assertThat(run.synthetic()).isFalse();
            // returnDirect: the verdict call ends the loop, the model is not called again.
            assertThat(model.calls).isEqualTo(2);
            assertThat(model.systemPrompts.getFirst()).isEqualTo(HarnessSystemPrompt.TOOL_MODE_TEXT);
            assertThat(model.toolNames.getFirst()).contains("probe", SubmitVerdictTool.NAME);
        });
    }

    @Test
    void aFailVerdictIsAGenuineFail() {
        val model = new ScriptedChatModel(verdict("FAIL", "balance is 0, expected 750", null));
        tool(model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.FAIL);
            assertThat(run.synthetic()).isFalse();
        });
    }

    @Test
    void theVerdictCallIsClosedInMemoryBeforeTheNextStep() {
        val model = new ScriptedChatModel(
                verdict("PASS", "ok", null),
                verdict("PASS", "ok again", null));
        tool(model).run(context -> {
            val stepRunner = context.getBean(LlmStepRunner.class);
            stepRunner.run(request(0));
            stepRunner.run(request(1));

            // Step 2's request carries step 1's verdict call *and* a response to it.
            assertThat(model.messageTypes.get(1)).containsExactly(
                    MessageType.SYSTEM,
                    MessageType.USER, MessageType.ASSISTANT, MessageType.TOOL,
                    MessageType.USER);
            val memory = context.getBean(ChatMemory.class).get("conversation");
            assertThat(memory.get(2)).isInstanceOfSatisfying(ToolResponseMessage.class, response ->
                    assertThat(response.getResponses()).singleElement().satisfies(r -> {
                        assertThat(r.name()).isEqualTo(SubmitVerdictTool.NAME);
                        assertThat(r.responseData()).isEqualTo(SubmitVerdictTool.ACKNOWLEDGEMENT);
                    }));
        });
    }

    @Test
    void aPlainTextVerdictIsStillAccepted() {
        val model = new ScriptedChatModel(text("{\"outcome\":\"PASS\",\"reasoning\":\"ok\",\"evidence\":[]}"));
        tool(model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(run.synthetic()).isFalse();
        });
    }

    @Test
    void endingWithoutAVerdictIsASyntheticFail() {
        val observer = mock(LlmStepRunnerCallback.class);
        val model = new ScriptedChatModel(text("All expectations are met."));
        tool(model).withBean("observer", LlmStepRunnerCallback.class, () -> observer).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.FAIL);
            assertThat(run.verdict().reasoning()).contains("without calling " + SubmitVerdictTool.NAME);
            assertThat(run.synthetic()).isTrue();
            verify(observer).responseUnparseable(any(StepRequest.class), any(Throwable.class));
        });
    }

    @Test
    void theLastOfSeveralVerdictsCounts() {
        val observer = mock(LlmStepRunnerCallback.class);
        // Turn 1 calls the verdict tool alongside another tool, so the loop continues;
        // turn 2 submits a different verdict.
        val model = new ScriptedChatModel(
                calls(new AssistantMessage.ToolCall("v1", "function", SubmitVerdictTool.NAME,
                                "{\"outcome\":\"FAIL\",\"reasoning\":\"premature\"}"),
                        new AssistantMessage.ToolCall("p1", "function", "probe", "{\"query\":\"balance\"}")),
                verdict("PASS", "final", null));
        tool(model).withBean("observer", LlmStepRunnerCallback.class, () -> observer).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(run.verdict().reasoning()).isEqualTo("final");
            verify(observer).verdictSubmittedMoreThanOnce(any(StepRequest.class), eq(2));
        });
    }

    @Test
    void openAiModelsGetOneToolCallPerTurnAndTheConfiguredToolChoice() {
        val auto = new ScriptedChatModel(verdict("PASS", "ok", null));
        tool(auto).run(context -> {
            context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(auto.options.getFirst().getParallelToolCalls()).isFalse();
            assertThat(auto.options.getFirst().getToolChoice()).isNull();
        });

        val required = new ScriptedChatModel(verdict("PASS", "ok", null));
        tool(required).withPropertyValues("inquisitor.harness.verdict.tool-choice=required").run(context -> {
            context.getBean(LlmStepRunner.class).run(request(0));

            assertThat(required.options.getFirst().getParallelToolCalls()).isFalse();
            assertThat(required.options.getFirst().getToolChoice()).isEqualTo("required");
        });
    }

    @Test
    void structuredOutputModeSendsNoVerdictToolOptions() {
        val observer = mock(LlmStepRunnerCallback.class);
        val model = new ScriptedChatModel(text("{\"outcome\":\"PASS\",\"reasoning\":\"ok\",\"evidence\":[]}"));
        structured(model)
                .withBean("observer", LlmStepRunnerCallback.class, () -> observer)
                .run(context -> {
                    context.getBean(LlmStepRunner.class).run(request(0));

                    assertThat(model.options.getFirst().getParallelToolCalls()).isNull();
                    verify(observer, never()).verdictSubmittedMoreThanOnce(any(), any(Integer.class));
                });
    }

    private ApplicationContextRunner structured(ChatModel model) {
        return runner.withBean(ChatModel.class, () -> model)
                .withPropertyValues("inquisitor.harness.verdict.mode=structured-output");
    }

    private ApplicationContextRunner tool(ChatModel model) {
        return runner.withBean(ChatModel.class, () -> model)
                .withPropertyValues("inquisitor.harness.verdict.mode=tool");
    }

    private static StepRequest request(int stepIndex) {
        return StepRequest.of("conversation", SCENARIO, SCENARIO.steps().get(stepIndex));
    }

    private static AssistantMessage text(String text) {
        return new AssistantMessage(text);
    }

    private static AssistantMessage toolCall(String name, String arguments) {
        return calls(new AssistantMessage.ToolCall("call-" + name, "function", name, arguments));
    }

    private static AssistantMessage verdict(String outcome, String reasoning, String evidence) {
        val arguments = evidence == null
                ? "{\"outcome\":\"%s\",\"reasoning\":\"%s\"}".formatted(outcome, reasoning)
                : "{\"outcome\":\"%s\",\"reasoning\":\"%s\",\"evidence\":\"%s\"}".formatted(outcome, reasoning, evidence);
        return calls(new AssistantMessage.ToolCall("call-verdict", "function", SubmitVerdictTool.NAME, arguments));
    }

    private static AssistantMessage calls(AssistantMessage.ToolCall... calls) {
        return AssistantMessage.builder().content("").toolCalls(List.of(calls)).build();
    }

    record Probe(String query) {
    }

    /** Replies with a fixed script and records what each model call received. */
    static final class ScriptedChatModel implements ChatModel {

        final Deque<AssistantMessage> replies;
        final List<List<MessageType>> messageTypes = new ArrayList<>();
        final List<String> systemPrompts = new ArrayList<>();
        final List<List<String>> toolNames = new ArrayList<>();
        final List<OpenAiChatOptions> options = new ArrayList<>();
        int calls;

        ScriptedChatModel(AssistantMessage... replies) {
            this.replies = new ArrayDeque<>(List.of(replies));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            val messages = prompt.getInstructions();
            messageTypes.add(messages.stream().map(Message::getMessageType).toList());
            systemPrompts.add(messages.stream().filter(SystemMessage.class::isInstance)
                    .map(Message::getText).findFirst().orElse(""));
            val requestOptions = (OpenAiChatOptions) prompt.getOptions();
            options.add(requestOptions);
            toolNames.add(requestOptions.getToolCallbacks().stream()
                    .map(callback -> callback.getToolDefinition().name()).toList());
            return new ChatResponse(List.of(new Generation(replies.removeFirst())));
        }

        @Override
        public ChatOptions getOptions() {
            return OpenAiChatOptions.builder().build();
        }
    }
}
