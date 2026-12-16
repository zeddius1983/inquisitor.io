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

import java.util.ArrayList;
import java.util.List;

import io.inquisitor.harness.autoconfigure.VerdictToolModeTest.ScriptedChatModel;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.tool.InquisitorTool;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import io.inquisitor.harness.tool.ToolCallbackDecorator;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Verifies {@link InquisitorTool @InquisitorTool} discovery: opted-in beans are offered to
 * the actor model and pass through {@link ToolCallbackDecorator}s, while plain {@code @Tool}
 * beans (e.g. the application's own AI tools) are not exposed.
 */
class InquisitorToolAnnotationTest {

    private static final Scenario SCENARIO = new Scenario("Scenario", "", List.of(
            new Step(1, "Check", "Verify outbox")), null);

    @Test
    void exposesInquisitorToolBeansThroughDecoratorsAndIgnoresPlainToolBeans() {
        val decorated = new ArrayList<String>();
        ToolCallbackDecorator decorator = callback -> new ObservedToolCallback(callback, decorated);
        val model = new ScriptedChatModel(
                toolCall("checkOutbox", "{\"recipient\":\"Nadia\"}"),
                verdict());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(InquisitorHarnessAutoConfiguration.class))
                .withBean(ChatModel.class, () -> model)
                .withBean(ToolCallbackDecorator.class, () -> decorator)
                .withBean(MarkedTool.class)
                .withBean(UnmarkedAppTool.class)
                .run(context -> {
                    val run = context.getBean(LlmStepRunner.class).run(StepRequest.of(
                            "conv", SCENARIO, SCENARIO.steps().getFirst()));

                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(model.toolNames.getFirst())
                            .contains("checkOutbox")
                            .doesNotContain("appInternalTool");
                    assertThat(decorated).containsExactly("checkOutbox");
                });
    }

    @Test
    void exposesFactoryMethodBeansMarkedWithInquisitorTool() {
        val model = new ScriptedChatModel(
                toolCall("factoryLookup", "{\"key\":\"k\"}"),
                verdict());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(InquisitorHarnessAutoConfiguration.class))
                .withUserConfiguration(FactoryToolConfig.class)
                .withBean(ChatModel.class, () -> model)
                .run(context -> {
                    val run = context.getBean(LlmStepRunner.class).run(StepRequest.of(
                            "conv", SCENARIO, SCENARIO.steps().getFirst()));

                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(model.toolNames.getFirst()).contains("factoryLookup");
                });
    }

    private static AssistantMessage toolCall(String name, String arguments) {
        return AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("call-" + name, "function", name, arguments))).build();
    }

    private static AssistantMessage verdict() {
        return AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall(
                "call-verdict", "function", SubmitVerdictTool.NAME,
                "{\"outcome\":\"PASS\",\"reasoning\":\"ok\"}"))).build();
    }

    @InquisitorTool
    static class MarkedTool {

        @Tool(description = "Check outbox")
        public String checkOutbox(String recipient) {
            return "notified:" + recipient;
        }
    }

    static class UnmarkedAppTool {

        @Tool(description = "Production AI tool that should not be exposed to the harness")
        public String appInternalTool(String input) {
            return input;
        }
    }

    static class FactoryTool {

        @Tool(description = "Lookup from a @Bean @InquisitorTool factory method")
        public String factoryLookup(String key) {
            return "value:" + key;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FactoryToolConfig {

        @Bean
        @InquisitorTool
        FactoryTool factoryTool() {
            return new FactoryTool();
        }
    }

    private record ObservedToolCallback(ToolCallback delegate, List<String> calls) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public String call(String toolInput) {
            return call(toolInput, null);
        }

        @Override
        public String call(String toolInput, @Nullable ToolContext toolContext) {
            calls.add(getToolDefinition().name());
            return delegate.call(toolInput, toolContext);
        }
    }
}
