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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.sun.net.httpserver.HttpServer;
import io.inquisitor.harness.autoconfigure.VerdictToolModeTest.ScriptedChatModel;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.tool.SubmitVerdictTool;
import io.inquisitor.harness.tool.ToolCallbackDecorator;
import lombok.val;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * A model that drops a required tool argument gets a tool error it can act on, retries
 * within the step, and the step can still pass; and provider tools go through any
 * {@link ToolCallbackDecorator} without the provider bean being replaced.
 */
class ToolErrorRetryTest {

    private static final Scenario SCENARIO = new Scenario("Scenario", "", List.of(
            new Step(1, "Ping", "GET /ping returns pong")), null);

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            val bytes = "{\"msg\":\"pong\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (val out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void aCallWithoutMethodIsRejectedAndTheRetryPasses() {
        val model = new ScriptedChatModel(
                toolCall("httpRequest", "{\"path\":\"/ping\"}"),
                toolCall("httpRequest", "{\"method\":\"GET\",\"path\":\"/ping\"}"),
                verdict());
        runner(model).run(context -> {
            val run = context.getBean(LlmStepRunner.class).run(StepRequest.of("conversation", SCENARIO,
                    SCENARIO.steps().getFirst()));

            assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
            assertThat(run.synthetic()).isFalse();
            assertThat(model.calls).isEqualTo(3);
            // Only the corrected call reached the application.
            assertThat(requests).hasValue(1);
            // The model was told what was wrong, through its chat memory.
            assertThat(toolResponses(context.getBean(ChatMemory.class)))
                    .first(InstanceOfAssertFactories.STRING)
                    .contains("Tool error: the method argument is missing. The request was not sent.");
        });
    }

    @Test
    void providerToolsPassThroughTheDecoratorsAndTheProviderBeanIsUnchanged() {
        val decorated = new ArrayList<String>();
        ToolCallbackDecorator decorator = callback -> new ObservedToolCallback(callback, decorated);
        val model = new ScriptedChatModel(toolCall("lookup", "{\"query\":\"x\"}"), verdict());
        runner(model)
                .withBean(LookupToolProvider.class, LookupToolProvider::new)
                .withBean(ToolCallbackDecorator.class, () -> decorator)
                // Injects the provider by its concrete type, as code does with MCP's provider.
                .withBean(ProviderUser.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ProviderUser.class).provider())
                            .isSameAs(context.getBean(LookupToolProvider.class));

                    val run = context.getBean(LlmStepRunner.class).run(StepRequest.of("conversation", SCENARIO,
                            SCENARIO.steps().getFirst()));

                    assertThat(run.verdict().outcome()).isEqualTo(Outcome.PASS);
                    assertThat(model.toolNames.getFirst()).contains("lookup", "httpRequest");
                    // The decorator saw the provider's tool call; the built-in tools are not provider tools.
                    assertThat(decorated).containsExactly("lookup");
                });
    }

    private ApplicationContextRunner runner(ChatModel model) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(InquisitorHarnessAutoConfiguration.class))
                .withPropertyValues("inquisitor.harness.targets.app.base-url=http://127.0.0.1:"
                        + server.getAddress().getPort())
                .withBean(ChatModel.class, () -> model);
    }

    private static List<String> toolResponses(ChatMemory memory) {
        return memory.get("conversation").stream()
                .filter(ToolResponseMessage.class::isInstance)
                .flatMap(message -> ((ToolResponseMessage) message).getResponses().stream())
                .map(ToolResponseMessage.ToolResponse::responseData)
                .toList();
    }

    private static AssistantMessage toolCall(String name, String arguments) {
        return AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("call-" + name, "function", name, arguments))).build();
    }

    private static AssistantMessage verdict() {
        return AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall(
                "call-verdict", "function", SubmitVerdictTool.NAME,
                "{\"outcome\":\"PASS\",\"reasoning\":\"pong\"}"))).build();
    }

    record Lookup(String query) {
    }

    /** A provider with one tool, standing in for MCP's {@code SyncMcpToolCallbackProvider}. */
    static final class LookupToolProvider implements ToolCallbackProvider {

        @Override
        public ToolCallback[] getToolCallbacks() {
            return new ToolCallback[] {FunctionToolCallback
                    .builder("lookup", (Function<Lookup, String>) ignored -> "found")
                    .inputType(Lookup.class).build()};
        }
    }

    /** A bean that injects the provider by its concrete type. */
    record ProviderUser(LookupToolProvider provider) {
    }

    /** Notes each call's tool name, then delegates. */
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
