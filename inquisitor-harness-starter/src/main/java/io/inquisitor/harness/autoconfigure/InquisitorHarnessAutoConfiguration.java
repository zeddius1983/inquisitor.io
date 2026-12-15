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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import javax.sql.DataSource;

import io.inquisitor.harness.HarnessDefaults;
import io.inquisitor.harness.config.InquisitorHarnessProperties;
import io.inquisitor.harness.config.VerdictToolChoice;
import io.inquisitor.harness.executor.HarnessSystemPrompt;
import io.inquisitor.harness.executor.LlmStepRunner;
import io.inquisitor.harness.executor.StepLoopLimitAdvisor;
import io.inquisitor.harness.executor.LlmStepRunnerCallback;
import io.inquisitor.harness.executor.ScenarioExecutionCallback;
import io.inquisitor.harness.executor.ScenarioExecutor;
import io.inquisitor.harness.executor.StepRunner;
import io.inquisitor.harness.executor.VerdictStrategy;
import io.inquisitor.harness.logging.HttpRequestLogger;
import io.inquisitor.harness.logging.LlmLoggerCallback;
import io.inquisitor.harness.logging.ModelMetadataAdvisor;
import io.inquisitor.harness.logging.ModelRegistry;
import io.inquisitor.harness.logging.ModelRole;
import io.inquisitor.harness.logging.SqlLogger;
import io.inquisitor.harness.logging.markdown.MarkdownHttpRequestLogger;
import io.inquisitor.harness.logging.markdown.MarkdownLlmLogger;
import io.inquisitor.harness.logging.markdown.MarkdownScenarioLogger;
import io.inquisitor.harness.logging.markdown.MarkdownSqlLogger;
import io.inquisitor.harness.logging.plain.PlainHttpRequestLogger;
import io.inquisitor.harness.logging.plain.PlainLlmLogger;
import io.inquisitor.harness.logging.plain.PlainScenarioLogger;
import io.inquisitor.harness.logging.plain.PlainSqlLogger;
import io.inquisitor.harness.parser.ScenarioParser;
import io.inquisitor.harness.tool.DataSourceRegistry;
import io.inquisitor.harness.tool.HttpRequestTool;
import io.inquisitor.harness.tool.HttpTarget;
import io.inquisitor.harness.tool.HttpTargetRegistry;
import io.inquisitor.harness.tool.InquisitorTool;
import io.inquisitor.harness.tool.SqlScriptTool;
import io.inquisitor.harness.tool.SqlTool;
import io.inquisitor.harness.tool.ToolCallbackDecorator;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Wires the harness: the tool registries, the built-in HTTP/SQL tools, the
 * {@link ChatClient} (system prompt + chat memory + every available tool), and the
 * {@link ScenarioExecutor} consumers run scenarios with.
 *
 * <p>The application's own {@link DataSource} is registered automatically (as
 * {@code "app"}); extra targets and datasources come from
 * {@link InquisitorHarnessProperties}. The application's HTTP target depends on the
 * (random) server port and so is registered by the JUnit layer once the server is up,
 * not here.
 *
 * <p>Tools offered to the model are aggregated from three sources: the built-in
 * {@link HttpRequestTool}/{@link SqlTool}/{@link SqlScriptTool}, any user-supplied {@link ToolCallback}
 * beans, and any {@link ToolCallbackProvider} beans (e.g. MCP). The tools of each provider
 * pass through any {@link ToolCallbackDecorator} beans (the evaluation starter records
 * their calls that way).
 */
// Ordered after the OpenAI model autoconfig so the ChatModel bean exists before our
// @ConditionalOnBean(ChatModel.class) is evaluated (afterName avoids a hard dependency).
@AutoConfiguration(afterName = "org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration")
@ConditionalOnClass(ChatClient.class)
@EnableConfigurationProperties(InquisitorHarnessProperties.class)
@Slf4j
public class InquisitorHarnessAutoConfiguration {

    /**
     * Order of the harness's {@link MessageChatMemoryAdvisor}: after Spring AI's
     * {@link ToolCallingAdvisor}, so chat memory records each tool call and response.
     */
    public static final int MEMORY_ADVISOR_ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 100;

    @Bean
    @ConditionalOnMissingBean
    ModelRegistry inquisitorModelRegistry() {
        return new ModelRegistry();
    }

    @Bean
    @ConditionalOnMissingBean(LlmLoggerCallback.class)
    LlmLoggerCallback inquisitorLlmLoggerCallback(
            InquisitorHarnessProperties properties,
            ModelRegistry models) {
        return switch (properties.logging().format()) {
            case PLAIN -> new PlainLlmLogger();
            case MARKDOWN -> new MarkdownLlmLogger(models);
        };
    }

    @Bean
    @ConditionalOnMissingBean
    ScenarioExecutionCallback inquisitorScenarioExecutionCallback(
            InquisitorHarnessProperties properties) {
        return switch (properties.logging().format()) {
            case PLAIN -> new PlainScenarioLogger();
            case MARKDOWN -> new MarkdownScenarioLogger();
        };
    }

    @Bean
    @ConditionalOnMissingBean
    HttpRequestLogger inquisitorHttpRequestLogger(InquisitorHarnessProperties properties) {
        return switch (properties.logging().format()) {
            case PLAIN -> new PlainHttpRequestLogger();
            case MARKDOWN -> new MarkdownHttpRequestLogger();
        };
    }

    @Bean
    @ConditionalOnMissingBean
    SqlLogger inquisitorSqlLogger(InquisitorHarnessProperties properties) {
        return switch (properties.logging().format()) {
            case PLAIN -> new PlainSqlLogger();
            case MARKDOWN -> new MarkdownSqlLogger();
        };
    }

    @Bean
    @ConditionalOnMissingBean
    ChatMemory inquisitorChatMemory(InquisitorHarnessProperties properties) {
        return MessageWindowChatMemory.builder()
                .maxMessages(properties.memory().maxMessages())
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    HttpTargetRegistry inquisitorHttpTargetRegistry(InquisitorHarnessProperties properties) {
        val registry = new HttpTargetRegistry();
        properties.targets().forEach((name, target) ->
                registry.register(name, new HttpTarget(target.baseUrl(), target.defaultHeaders())));
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    DataSourceRegistry inquisitorDataSourceRegistry(
            InquisitorHarnessProperties properties, ObjectProvider<DataSource> applicationDataSource) {

        val registry = new DataSourceRegistry();
        val appDataSource = applicationDataSource.getIfUnique();
        if (appDataSource != null) {
            registry.register(HarnessDefaults.APPLICATION, appDataSource);
        }
        properties.datasources().forEach((name, ds) -> registry.register(name, toDataSource(ds)));
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    HttpRequestTool inquisitorHttpRequestTool(
            HttpTargetRegistry registry,
            HttpRequestLogger logger) {
        return new HttpRequestTool(registry, logger);
    }

    @Bean
    @ConditionalOnMissingBean
    SqlTool inquisitorSqlTool(DataSourceRegistry registry, SqlLogger logger) {
        return new SqlTool(registry, logger);
    }

    @Bean
    @ConditionalOnMissingBean
    SqlScriptTool inquisitorSqlScriptTool(
            DataSourceRegistry registry, InquisitorHarnessProperties properties, SqlLogger logger) {
        return new SqlScriptTool(registry, properties.sql().scriptLocations(), logger);
    }

    // The built-in tools are exposed as individual ToolCallback beans (each tool has one
    // @Tool method) so the optional evaluation starter can decorate them — a
    // BeanPostProcessor wrapping each ToolCallback to record its calls — without the core
    // depending on evaluation. The ChatClient below aggregates all ToolCallback beans.
    @Bean
    @ConditionalOnMissingBean(name = "inquisitorHttpRequestToolCallback")
    ToolCallback inquisitorHttpRequestToolCallback(HttpRequestTool httpRequestTool) {
        return ToolCallbacks.from(httpRequestTool)[0];
    }

    @Bean
    @ConditionalOnMissingBean(name = "inquisitorSqlToolCallback")
    ToolCallback inquisitorSqlToolCallback(SqlTool sqlTool) {
        return ToolCallbacks.from(sqlTool)[0];
    }

    @Bean
    @ConditionalOnMissingBean(name = "inquisitorSqlScriptToolCallback")
    ToolCallback inquisitorSqlScriptToolCallback(SqlScriptTool sqlScriptTool) {
        return ToolCallbacks.from(sqlScriptTool)[0];
    }

    @Bean
    @ConditionalOnMissingBean
    ScenarioParser inquisitorScenarioParser() {
        return new ScenarioParser();
    }

    @Bean
    @ConditionalOnBean(ChatModel.class)
    @ConditionalOnMissingBean
    ChatClient inquisitorChatClient(
            ChatModel chatModel,
            ChatMemory chatMemory,
            InquisitorHarnessProperties properties,
            ListableBeanFactory beanFactory,
            ObjectProvider<ToolCallback> toolCallbacks,
            ObjectProvider<ToolCallbackProvider> toolCallbackProviders,
            ObjectProvider<ToolCallbackDecorator> toolCallbackDecorators,
            ObjectProvider<Advisor> advisors,
            ModelRegistry models) {

        // Every tool the model may call, as ToolCallbacks: the built-in HTTP/SQL adapters,
        // any user-supplied ToolCallback beans, any ToolCallbackProvider beans (e.g. MCP),
        // and any beans opted in with @InquisitorTool. Spring AI's unified
        // defaultTools(Object...) takes callbacks and providers alike. When the evaluation
        // starter is active it has already decorated each ToolCallback bean to record calls;
        // the core is unaware of that here.
        //
        // Provider beans can't be replaced the same way: code injects them by concrete
        // type (SyncMcpToolCallbackProvider), so their tools — and @InquisitorTool beans —
        // are decorated here instead, by any ToolCallbackDecorator beans (the evaluation
        // starter contributes one).
        val decorator = toolCallbackDecorators.orderedStream()
                .reduce((first, second) -> callback -> second.decorate(first.decorate(callback)))
                .orElse(null);
        val tools = new ArrayList<>();
        toolCallbacks.orderedStream().forEach(tools::add);
        toolCallbackProviders.orderedStream()
                .map(provider -> decorator == null ? provider : ToolCallbackDecorator.decorating(provider, decorator))
                .forEach(tools::add);
        val annotatedTools = beanFactory.getBeansWithAnnotation(InquisitorTool.class).values().stream()
                .filter(bean -> !(bean instanceof ToolCallback) && !(bean instanceof ToolCallbackProvider))
                .toArray();
        if (annotatedTools.length > 0) {
            val provider = ToolCallbackProvider.from(ToolCallbacks.from(annotatedTools));
            tools.add(decorator == null ? provider : ToolCallbackDecorator.decorating(provider, decorator));
        }

        // Built-in advisors first, then any contributed by the context (e.g. the optional
        // OpenAPI-discovery plugin's OpenApiAdvisor), in Advisor#getOrder() order. With no
        // extra advisor beans this is identical to the chat-memory + logging defaults.
        //
        // The memory advisor is ordered inside the tool-calling loop (after Spring AI's
        // auto-registered ToolCallingAdvisor), not around it. Around it, memory would see
        // only the step's user message and the final verdict, so a later step would never
        // see an earlier step's tool calls or responses — only the model's own verdicts,
        // which nudges it to answer from those instead of calling tools. Inside the loop,
        // memory records every iteration, and Spring AI turns off the tool advisor's own
        // history in favour of it.
        val advisorList = new ArrayList<Advisor>(List.of(
                MessageChatMemoryAdvisor.builder(chatMemory)
                        .order(MEMORY_ADVISOR_ORDER)
                        .build(),
                // Also inside the tool loop, before memory: stops a step after
                // step.max-model-calls model calls, so a model repeating a tool call
                // fails fast instead of running until the context fills up.
                new StepLoopLimitAdvisor(properties.step().maxModelCalls()),
                new ModelMetadataAdvisor(ModelRole.ACTOR, models),
                // Logs each request/response (incl. tool-call round-trips) at DEBUG
                // under org.springframework.ai — silent unless that logger is enabled.
                new SimpleLoggerAdvisor()));
        advisors.orderedStream().forEach(advisorList::add);

        return ChatClient.builder(chatModel)
                .defaultSystem(HarnessSystemPrompt.text(properties.verdict().mode()))
                .defaultAdvisors(advisorList.toArray(Advisor[]::new))
                .defaultTools(tools.toArray())
                .build();
    }

    // Concrete type so the evaluation autoconfiguration can inject and wrap it. It is a
    // StepRunner, so it satisfies the executor below unless a @Primary wrapper is present.
    @Bean
    @ConditionalOnBean(ChatClient.class)
    @ConditionalOnMissingBean
    LlmStepRunner inquisitorLlmStepRunner(
            ChatClient chatClient,
            ObjectProvider<LlmStepRunnerCallback> callbacks,
            InquisitorHarnessProperties properties,
            ObjectProvider<ChatMemory> chatMemory,
            ObjectProvider<ChatModel> chatModel) {
        val callback = callbacks.orderedStream()
                .reduce(LlmStepRunnerCallback.NO_OP, LlmStepRunnerCallback::andThen);
        val strategy = switch (properties.verdict().mode()) {
            case STRUCTURED_OUTPUT -> VerdictStrategy.STRUCTURED_OUTPUT;
            case TOOL -> new VerdictStrategy.VerdictTool(
                    chatMemory.getIfUnique(),
                    verdictToolOptions(chatModel.getIfUnique(), properties.verdict().toolChoice()));
        };
        return new LlmStepRunner(chatClient, callback, strategy);
    }

    /**
     * Per-request options for verdict-tool mode on an OpenAI-compatible model: one tool call
     * per turn, so a verdict is never submitted alongside another call (Spring AI ends the
     * tool loop on the verdict only when it is the turn's sole call), and, with
     * {@code tool-choice: required}, no plain-text replies. Other chat models get none.
     */
    static @Nullable Supplier<OpenAiChatOptions.Builder> verdictToolOptions(
            @Nullable ChatModel chatModel, VerdictToolChoice toolChoice) {
        if (chatModel == null || !(chatModel.getOptions() instanceof OpenAiChatOptions)) {
            // Tool mode is the default, so this is informational: it still works, and a verdict
            // submitted alongside another call is handled (the last verdict counts).
            log.info("Verdict-tool mode: the chat model is not OpenAI-compatible, so parallel tool "
                    + "calls stay enabled and tool-choice '{}' is not applied", toolChoice);
            return null;
        }
        return () -> {
            val options = OpenAiChatOptions.builder().parallelToolCalls(false);
            if (toolChoice == VerdictToolChoice.REQUIRED) {
                options.toolChoice("required");
            }
            return options;
        };
    }

    @Bean
    @ConditionalOnBean(StepRunner.class)
    @ConditionalOnMissingBean
    ScenarioExecutor inquisitorScenarioExecutor(
            StepRunner stepRunner,
            ObjectProvider<ScenarioExecutionCallback> callbacks) {
        val callback = callbacks.orderedStream()
                .reduce(ScenarioExecutionCallback.NO_OP, ScenarioExecutionCallback::andThen);
        return new ScenarioExecutor(stepRunner, callback);
    }

    private static DataSource toDataSource(InquisitorHarnessProperties.Datasource properties) {
        val dataSource = new DriverManagerDataSource(
                properties.url(), properties.username(), properties.password());
        if (properties.driverClassName() != null) {
            dataSource.setDriverClassName(properties.driverClassName());
        }
        return dataSource;
    }
}
