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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import io.inquisitor.harness.autoconfigure.VerdictToolModeTest.Probe;
import io.inquisitor.harness.autoconfigure.VerdictToolModeTest.ScriptedChatModel;
import io.inquisitor.harness.config.InquisitorHarnessProperties;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.LlmStepRunnerCallback;
import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The per-step model-call limit ({@code inquisitor.harness.step.max-model-calls}). */
class StepLoopLimitTest {

    private static final Scenario SCENARIO = new Scenario("Scenario", "", List.of(
            new Step(1, "Read", "Read the balance"),
            new Step(2, "Read again", "Read the balance again")), null);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(InquisitorHarnessAutoConfiguration.class))
            .withBean("probeTool", ToolCallback.class, () -> FunctionToolCallback
                    .builder("probe", (Function<Probe, String>) ignored -> "{\"balance\": 750}")
                    .inputType(Probe.class).build());

    @ParameterizedTest
    @ValueSource(strings = {"tool", "structured-output"})
    void aStepThatKeepsCallingToolsIsStoppedAtTheLimitAsASyntheticFail(String mode) {
        val observer = mock(LlmStepRunnerCallback.class);
        val model = new ScriptedChatModel(probes(30));
        runner.withBean(ChatModel.class, () -> model)
                .withBean("observer", LlmStepRunnerCallback.class, () -> observer)
                .withPropertyValues("inquisitor.harness.verdict.mode=" + mode,
                        "inquisitor.harness.step.max-model-calls=5")
                .run(context -> {
                    val run = context.getBean(LlmStepRunner.class).run(request(0));

                    assertThat(model.calls).isEqualTo(5);
                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.FAIL);
                    assertThat(run.verdict().reasoning())
                            .contains("5 model calls")
                            .contains("inquisitor.harness.step.max-model-calls");
                    assertThat(run.synthetic()).isTrue();
                    verify(observer).stepLoopLimitReached(any(StepRequest.class), eq(5));
                    verify(observer).stepCompleted(any(StepRequest.class), eq(run));
                });
    }

    @Test
    void theRefusedCallIsNotWrittenToTheConversation() {
        val model = new ScriptedChatModel(probes(30));
        runner.withBean(ChatModel.class, () -> model)
                .withPropertyValues("inquisitor.harness.step.max-model-calls=2")
                .run(context -> {
                    context.getBean(LlmStepRunner.class).run(request(0));

                    // The step's message, the 1st call, its response and the 2nd call. The
                    // refused 3rd request, which would have stored the 2nd call's response,
                    // never reached the memory advisor.
                    val memory = context.getBean(ChatMemory.class).get("conversation");
                    assertThat(memory).hasSize(4);
                    assertThat(memory.getLast()).isInstanceOf(AssistantMessage.class);
                });
    }

    @Test
    void aStepThatEndsAtTheLimitIsUnchanged() {
        val observer = mock(LlmStepRunnerCallback.class);
        val model = new ScriptedChatModel(probe(), probe(), verdict());
        runner.withBean(ChatModel.class, () -> model)
                .withBean("observer", LlmStepRunnerCallback.class, () -> observer)
                .withPropertyValues("inquisitor.harness.step.max-model-calls=3")
                .run(context -> {
                    val run = context.getBean(LlmStepRunner.class).run(request(0));

                    assertThat(model.calls).isEqualTo(3);
                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(run.synthetic()).isFalse();
                    verify(observer, never()).stepLoopLimitReached(any(), anyInt());
                });
    }

    @Test
    void theCountStartsAgainForEachStep() {
        val model = new ScriptedChatModel(probe(), probe(), verdict(), probe(), probe(), verdict());
        runner.withBean(ChatModel.class, () -> model)
                .withPropertyValues("inquisitor.harness.step.max-model-calls=3")
                .run(context -> {
                    val stepRunner = context.getBean(LlmStepRunner.class);

                    assertThat(stepRunner.run(request(0)).verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(stepRunner.run(request(1)).verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(model.calls).isEqualTo(6);
                });
    }

    @Test
    void theLimitDefaultsTo25AndIsConfigurable() {
        runner.run(context -> assertThat(context.getBean(InquisitorHarnessProperties.class).step().maxModelCalls())
                .isEqualTo(InquisitorHarnessProperties.Step.DEFAULT_MAX_MODEL_CALLS)
                .isEqualTo(25));
        runner.withPropertyValues("inquisitor.harness.step.max-model-calls=40")
                .run(context -> assertThat(
                        context.getBean(InquisitorHarnessProperties.class).step().maxModelCalls()).isEqualTo(40));
        runner.withPropertyValues("inquisitor.harness.step.max-model-calls=0")
                .run(context -> assertThat(context).hasFailed());
    }

    private static StepRequest request(int stepIndex) {
        return StepRequest.of("conversation", SCENARIO, SCENARIO.steps().get(stepIndex));
    }

    private static AssistantMessage[] probes(int count) {
        val replies = new ArrayList<AssistantMessage>(Collections.nCopies(count, (AssistantMessage) null));
        replies.replaceAll(ignored -> probe());
        return replies.toArray(AssistantMessage[]::new);
    }

    private static AssistantMessage probe() {
        return calls(new AssistantMessage.ToolCall("call-probe", "function", "probe", "{\"query\":\"balance\"}"));
    }

    private static AssistantMessage verdict() {
        return calls(new AssistantMessage.ToolCall("call-verdict", "function", SubmitVerdictTool.NAME,
                "{\"outcome\":\"PASS\",\"reasoning\":\"ok\"}"));
    }

    private static AssistantMessage calls(AssistantMessage.ToolCall... calls) {
        return AssistantMessage.builder().content("").toolCalls(List.of(calls)).build();
    }
}
