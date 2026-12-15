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

package io.inquisitor.harness.evaluation.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import io.inquisitor.harness.autoconfigure.InquisitorHarnessAutoConfiguration;
import io.inquisitor.harness.evaluation.EvaluationFailOn;
import io.inquisitor.harness.evaluation.EvaluationProperties;
import io.inquisitor.harness.evaluation.EvaluationStepRunner;
import io.inquisitor.harness.evaluation.EvaluationStepRunnerCallback;
import io.inquisitor.harness.evaluation.RecordingToolCallback;
import io.inquisitor.harness.evaluation.StepEvaluationRecorder;
import io.inquisitor.harness.evaluation.logging.EvaluationLoggerCallback;
import io.inquisitor.harness.evaluation.logging.MarkdownEvaluationLogger;
import io.inquisitor.harness.evaluation.logging.PlainEvaluationLogger;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.ScenarioExecutor;
import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.executor.StepRunner;
import io.inquisitor.harness.logging.ModelRegistry;
import io.inquisitor.harness.logging.ModelRole;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.model.StepVerdict;
import io.inquisitor.harness.tool.InquisitorTool;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import io.inquisitor.harness.tool.ToolCallbackDecorator;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.ai.evaluation.Evaluator;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

class InquisitorEvaluationAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    InquisitorHarnessAutoConfiguration.class, InquisitorEvaluationAutoConfiguration.class))
            .withBean(ChatModel.class, () -> mock(ChatModel.class));

    @Test
    void evaluationIsOffByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(StepEvaluationRecorder.class);
            assertThat(context).doesNotHaveBean(Evaluator.class);
            assertThat(context.getBean(StepRunner.class)).isInstanceOf(LlmStepRunner.class);
            assertThat(context).hasSingleBean(ScenarioExecutor.class);
        });
    }

    @Test
    void wrapsTheRunnerWithEvaluationWhenEnabled() {
        runner.withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model",
                        "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                        "inquisitor.harness.evaluation.api-key=test-key")
                .run(context -> {
                    assertThat(context).hasSingleBean(StepEvaluationRecorder.class);
                    assertThat(context).hasSingleBean(Evaluator.class);
                    assertThat(context).hasSingleBean(EvaluationLoggerCallback.class);
                    assertThat(context.getBean(EvaluationLoggerCallback.class))
                            .isInstanceOf(PlainEvaluationLogger.class);
                    assertThat(context.getBeansOfType(EvaluationStepRunnerCallback.class))
                            .hasSize(2);
                    // The @Primary wrapper is what the executor resolves.
                    assertThat(context.getBean(StepRunner.class)).isInstanceOf(EvaluationStepRunner.class);
                    assertThat(context).hasSingleBean(ScenarioExecutor.class);
                    val models = context.getBean(ModelRegistry.class);
                    assertThat(models.actualModel(ModelRole.ACTOR)).isEmpty();
                    assertThat(models.actualModel(ModelRole.JUDGE)).isEmpty();
                });
    }

    @Test
    void usesMarkdownEvaluationLoggerWhenConfigured() {
        runner.withPropertyValues(
                        "inquisitor.harness.logging.format=markdown",
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model",
                        "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                        "inquisitor.harness.evaluation.api-key=test-key")
                .run(context -> assertThat(context.getBean(EvaluationLoggerCallback.class))
                        .isInstanceOf(MarkdownEvaluationLogger.class));
    }

    @Test
    void backsOffForACustomEvaluationLoggerCallback() {
        val callback = mock(EvaluationLoggerCallback.class);

        runner.withBean(EvaluationLoggerCallback.class, () -> callback)
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model",
                        "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                        "inquisitor.harness.evaluation.api-key=test-key")
                .run(context -> assertThat(context.getBean(EvaluationLoggerCallback.class))
                        .isSameAs(callback));
    }

    @Test
    void composesContributedEvaluationCallbackBetweenRecorderAndLogger() {
        val observer = mock(EvaluationStepRunnerCallback.class);

        runner.withBean("evaluationObserver", EvaluationStepRunnerCallback.class, () -> observer)
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model",
                        "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                        "inquisitor.harness.evaluation.api-key=test-key")
                .run(context -> {
                    assertThat(context.getBeansOfType(EvaluationStepRunnerCallback.class))
                            .hasSize(3);
                    val stepRunner = context.getBean(EvaluationStepRunner.class);
                    val callback = (EvaluationStepRunnerCallback) ReflectionTestUtils
                            .getField(stepRunner, "callback");
                    val scenario = new Scenario("Scenario", "", List.of(
                            new Step(1, "Step", "Run it")), null);
                    val request = StepRequest.of(
                            "conversation", scenario, scenario.steps().getFirst());
                    val actorRun = new StepRun(
                            new StepVerdict(Outcome.PASS, "done", List.of()),
                            List.of(), Duration.ZERO);

                    callback.evaluationStarted(request, actorRun);

                    verify(observer).evaluationStarted(request, actorRun);
                });
    }

    @Test
    void failsFastWhenEnabledWithoutAJudgeModel() {
        runner.withPropertyValues("inquisitor.harness.evaluation.enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void failOnDefaultsToNoneAndBindsEachLevel() {
        val enabled = runner.withPropertyValues(
                "inquisitor.harness.evaluation.enabled=true",
                "inquisitor.harness.evaluation.model=judge-model",
                "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                "inquisitor.harness.evaluation.api-key=test-key");
        enabled.run(context -> assertThat(context.getBean(EvaluationProperties.class).failOn())
                .isEqualTo(EvaluationFailOn.NONE));
        enabled.withPropertyValues("inquisitor.harness.evaluation.fail-on=contradicted")
                .run(context -> assertThat(context.getBean(EvaluationProperties.class).failOn())
                        .isEqualTo(EvaluationFailOn.CONTRADICTED));
        enabled.withPropertyValues("inquisitor.harness.evaluation.fail-on=unsupported")
                .run(context -> assertThat(context.getBean(EvaluationProperties.class).failOn())
                        .isEqualTo(EvaluationFailOn.UNSUPPORTED));
        enabled.withPropertyValues("inquisitor.harness.evaluation.fail-on=partially-grounded")
                .run(context -> assertThat(context.getBean(EvaluationProperties.class).failOn())
                        .isEqualTo(EvaluationFailOn.PARTIALLY_GROUNDED));
        enabled.withPropertyValues("inquisitor.harness.evaluation.fail-on=sometimes")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theConfiguredFailOnReachesTheEvaluationRunner() {
        val scenario = new Scenario("Transfer", "", List.of(new Step(1, "Verify", "read both accounts")), null);
        val actor = mock(LlmStepRunner.class);
        when(actor.run(any())).thenReturn(new StepRun(
                new StepVerdict(Outcome.PASS, "Carol has 1250", List.of()), List.of(), Duration.ZERO));
        Evaluator judge = request -> new EvaluationResponse(false, 0.0f, "no GET call in the trace",
                Map.of("category", "CONTRADICTED"));
        val enabled = runner
                .withBean(LlmStepRunner.class, () -> actor)
                .withBean(Evaluator.class, () -> judge)
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model");

        enabled.withPropertyValues("inquisitor.harness.evaluation.fail-on=contradicted").run(context -> {
            val run = context.getBean(StepRunner.class)
                    .run(StepRequest.of("conv", scenario, scenario.steps().getFirst()));
            assertThat(run.verdict().outcome()).isEqualTo(Outcome.FAIL);
            assertThat(context.getBean(StepEvaluationRecorder.class).records())
                    .singleElement().satisfies(record -> assertThat(record.overruled()).isTrue());
        });
        enabled.run(context -> assertThat(context.getBean(StepRunner.class)
                .run(StepRequest.of("conv", scenario, scenario.steps().getFirst())).verdict().outcome())
                .isEqualTo(Outcome.PASS));
    }

    @Test
    void recordsTheToolsOfProvidersWithoutReplacingTheProviderBean() {
        ToolCallback lookup = FunctionToolCallback
                .builder("lookup", (Function<String, String>) ignored -> "found")
                .inputType(String.class).build();
        runner.withBean(ToolCallbackProvider.class, () -> ToolCallbackProvider.from(lookup))
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model",
                        "inquisitor.harness.evaluation.base-url=http://localhost:9999",
                        "inquisitor.harness.evaluation.api-key=test-key")
                .run(context -> {
                    // The provider bean is left as it is; its tools are decorated instead.
                    assertThat(context.getBean(ToolCallbackProvider.class).getToolCallbacks())
                            .singleElement().isSameAs(lookup);
                    val decorator = context.getBean(ToolCallbackDecorator.class);
                    val recording = decorator.decorate(lookup);
                    assertThat(recording).isInstanceOf(RecordingToolCallback.class);
                    // Never wrapped twice.
                    assertThat(decorator.decorate(recording)).isSameAs(recording);
                });
    }

    @Test
    void providerToolCallsReachTheJudgeTrace() {
        ToolCallback lookup = FunctionToolCallback
                .builder("lookup", (Function<Lookup, String>) input -> "found:" + input.query())
                .inputType(Lookup.class).build();
        val replies = new ArrayDeque<>(List.of(
                AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("c1", "function", "lookup", "{\"query\":\"x\"}"))).build(),
                AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("c2", "function", SubmitVerdictTool.NAME,
                                "{\"outcome\":\"PASS\",\"reasoning\":\"found x\"}"))).build()));
        ChatModel actorModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(replies.removeFirst())));
            }

            @Override
            public ChatOptions getOptions() {
                return OpenAiChatOptions.builder().build();
            }
        };
        val judgeRequest = new AtomicReference<EvaluationRequest>();
        Evaluator judge = request -> {
            judgeRequest.set(request);
            return new EvaluationResponse(true, 1.0f, "grounded", Map.of("category", "GROUNDED"));
        };
        val scenario = new Scenario("Custom", "", List.of(new Step(1, "Lookup", "look up x")), null);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        InquisitorHarnessAutoConfiguration.class, InquisitorEvaluationAutoConfiguration.class))
                .withBean(ChatModel.class, () -> actorModel)
                .withBean(ToolCallbackProvider.class, () -> ToolCallbackProvider.from(lookup))
                .withBean(Evaluator.class, () -> judge)
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model")
                .run(context -> {
                    val run = context.getBean(StepRunner.class)
                            .run(StepRequest.of("conv", scenario, scenario.steps().getFirst()));

                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(run.toolCalls()).singleElement().satisfies(record -> {
                        assertThat(record.toolName()).isEqualTo("lookup");
                        assertThat(record.result()).contains("found:x");
                    });
                    assertThat(judgeRequest.get()).isNotNull();
                    assertThat(judgeRequest.get().getDataList()).extracting(Document::getText)
                            .singleElement()
                            .asString()
                            .contains("#0 lookup(")
                            .contains("found:x");
                });
    }

    record Lookup(String query) {
    }

    @Test
    void annotatedInquisitorToolCallsReachTheJudgeTrace() {
        val replies = new ArrayDeque<>(List.of(
                AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("c1", "function", "outboxCheck", "{\"recipient\":\"Nadia\"}"))).build(),
                AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("c2", "function", SubmitVerdictTool.NAME,
                                "{\"outcome\":\"PASS\",\"reasoning\":\"notified Nadia\"}"))).build()));
        ChatModel actorModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(replies.removeFirst())));
            }

            @Override
            public ChatOptions getOptions() {
                return OpenAiChatOptions.builder().build();
            }
        };
        val judgeRequest = new AtomicReference<EvaluationRequest>();
        Evaluator judge = request -> {
            judgeRequest.set(request);
            return new EvaluationResponse(true, 1.0f, "grounded", Map.of("category", "GROUNDED"));
        };
        val scenario = new Scenario("Custom", "", List.of(new Step(1, "Notify", "check Nadia")), null);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        InquisitorHarnessAutoConfiguration.class, InquisitorEvaluationAutoConfiguration.class))
                .withBean(ChatModel.class, () -> actorModel)
                .withBean(AnnotatedOutboxTool.class)
                .withBean(Evaluator.class, () -> judge)
                .withPropertyValues(
                        "inquisitor.harness.evaluation.enabled=true",
                        "inquisitor.harness.evaluation.model=judge-model")
                .run(context -> {
                    val run = context.getBean(StepRunner.class)
                            .run(StepRequest.of("conv", scenario, scenario.steps().getFirst()));

                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(run.toolCalls()).singleElement().satisfies(record -> {
                        assertThat(record.toolName()).isEqualTo("outboxCheck");
                        assertThat(record.result()).contains("sent:Nadia");
                    });
                    assertThat(judgeRequest.get()).isNotNull();
                    assertThat(judgeRequest.get().getDataList()).extracting(Document::getText)
                            .singleElement()
                            .asString()
                            .contains("#0 outboxCheck(")
                            .contains("sent:Nadia");
                });
    }

    @InquisitorTool
    static class AnnotatedOutboxTool {

        @Tool(description = "Check outbox")
        public String outboxCheck(String recipient) {
            return "sent:" + recipient;
        }
    }
}
