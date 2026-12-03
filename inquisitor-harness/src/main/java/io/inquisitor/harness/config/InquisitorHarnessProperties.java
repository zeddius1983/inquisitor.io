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

package io.inquisitor.harness.config;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Extra HTTP targets and datasources the harness exposes to the model, beyond the
 * application under test (which the starter registers automatically). Bound from
 * {@code inquisitor.harness.*}.
 *
 * <p>A scenario only needs to name a target/datasource when more than one is
 * registered; with a single entry the name may be omitted.
 *
 * @param targets     extra HTTP targets, keyed by the name a scenario refers to
 * @param datasources extra JDBC datasources, keyed by the name a scenario refers to
 * @param logging     harness logging presentation settings
 * @param sql         SQL tool settings
 * @param memory      scenario chat-memory settings
 * @param verdict     how the actor model reports a step's verdict
 * @param step        per-step limits
 */
@ConfigurationProperties("inquisitor.harness")
public record InquisitorHarnessProperties(
        Map<String, Target> targets,
        Map<String, Datasource> datasources,
        Logging logging,
        Sql sql,
        Memory memory,
        Verdict verdict,
        Step step) {

    @ConstructorBinding
    public InquisitorHarnessProperties {
        targets = targets == null ? Map.of() : Map.copyOf(targets);
        datasources = datasources == null ? Map.of() : Map.copyOf(datasources);
        logging = logging == null ? new Logging(HarnessLoggingFormat.PLAIN) : logging;
        sql = sql == null ? new Sql(List.of()) : sql;
        memory = memory == null ? new Memory(Memory.DEFAULT_MAX_MESSAGES) : memory;
        verdict = verdict == null ? new Verdict(null, null) : verdict;
        step = step == null ? new Step(Step.DEFAULT_MAX_MODEL_CALLS) : step;
    }

    /**
     * Creates properties with the default step settings, for source compatibility.
     *
     * @param targets     extra HTTP targets, keyed by name
     * @param datasources extra JDBC datasources, keyed by name
     * @param logging     harness logging presentation settings
     * @param sql         SQL tool settings
     * @param memory      scenario chat-memory settings
     * @param verdict     how the actor model reports a step's verdict
     */
    public InquisitorHarnessProperties(
            Map<String, Target> targets,
            Map<String, Datasource> datasources,
            Logging logging,
            Sql sql,
            Memory memory,
            Verdict verdict) {
        this(targets, datasources, logging, sql, memory, verdict, null);
    }

    /**
     * Creates properties with the default verdict settings, for source compatibility.
     *
     * @param targets     extra HTTP targets, keyed by name
     * @param datasources extra JDBC datasources, keyed by name
     * @param logging     harness logging presentation settings
     * @param sql         SQL tool settings
     * @param memory      scenario chat-memory settings
     */
    public InquisitorHarnessProperties(
            Map<String, Target> targets,
            Map<String, Datasource> datasources,
            Logging logging,
            Sql sql,
            Memory memory) {
        this(targets, datasources, logging, sql, memory, null, null);
    }

    /**
     * Creates properties with the default memory settings, for source compatibility.
     *
     * @param targets     extra HTTP targets, keyed by name
     * @param datasources extra JDBC datasources, keyed by name
     * @param logging     harness logging presentation settings
     * @param sql         SQL tool settings
     */
    public InquisitorHarnessProperties(
            Map<String, Target> targets,
            Map<String, Datasource> datasources,
            Logging logging,
            Sql sql) {
        this(targets, datasources, logging, sql, null, null, null);
    }

    /**
     * Creates properties with the default SQL settings, for source compatibility.
     *
     * @param targets     extra HTTP targets, keyed by name
     * @param datasources extra JDBC datasources, keyed by name
     * @param logging     harness logging presentation settings
     */
    public InquisitorHarnessProperties(
            Map<String, Target> targets,
            Map<String, Datasource> datasources,
            Logging logging) {
        this(targets, datasources, logging, new Sql(List.of()));
    }

    /**
     * Creates plain-logging properties for standalone source compatibility.
     *
     * @param targets extra HTTP targets, keyed by name
     * @param datasources extra JDBC datasources, keyed by name
     */
    public InquisitorHarnessProperties(
            Map<String, Target> targets,
            Map<String, Datasource> datasources) {
        this(targets, datasources, new Logging(HarnessLoggingFormat.PLAIN));
    }

    /**
     * SQL tool settings.
     *
     * @param scriptLocations the {@code classpath:} roots the SQL script tool looks up
     *                        script files under (in any subdirectory); defaults to
     *                        {@code classpath:fixtures/}
     */
    @SuppressWarnings("ConstantValue") // binding passes null for an unset list
    public record Sql(List<String> scriptLocations) {

        /** Where the SQL script tool looks for script files when none are configured. */
        public static final String DEFAULT_SCRIPT_LOCATION = "classpath:fixtures/";

        public Sql {
            scriptLocations = scriptLocations == null || scriptLocations.isEmpty()
                    ? List.of(DEFAULT_SCRIPT_LOCATION)
                    : List.copyOf(scriptLocations);
        }
    }

    /**
     * Scenario chat-memory settings. All steps of a scenario share one conversation;
     * it records each step's message, every tool call and tool response, and the
     * verdict, so later steps see the real responses of earlier ones.
     *
     * @param maxMessages how many of the most recent messages the conversation keeps;
     *                    defaults to {@value #DEFAULT_MAX_MESSAGES}. A step stores at
     *                    least three messages (step, verdict, plus a call and response
     *                    per tool call), so a low limit drops the start of a long
     *                    scenario — including the scenario description sent with step 1
     */
    public record Memory(@DefaultValue("200") int maxMessages) {

        /** The default {@link #maxMessages()}. */
        public static final int DEFAULT_MAX_MESSAGES = 200;

        public Memory {
            if (maxMessages <= 0) {
                throw new IllegalArgumentException(
                        "inquisitor.harness.memory.max-messages must be positive: " + maxMessages);
            }
        }
    }

    /**
     * How the actor model reports a step's verdict.
     *
     * @param mode       {@code tool} (default): the step ends with a call to the
     *                   {@code submitVerdict} tool, so every turn of a step is a tool call;
     *                   {@code structured-output}: the step ends with a JSON verdict in
     *                   plain text
     * @param toolChoice in {@code tool} mode, the {@code tool_choice} sent with each model
     *                   call: {@code auto} (default) or {@code required}, which forbids
     *                   plain-text replies. Applied only for OpenAI-compatible chat models
     */
    public record Verdict(VerdictMode mode, VerdictToolChoice toolChoice) {

        public Verdict(
                @DefaultValue("tool") @Nullable VerdictMode mode,
                @DefaultValue("auto") @Nullable VerdictToolChoice toolChoice) {
            this.mode = mode == null ? VerdictMode.TOOL : mode;
            this.toolChoice = toolChoice == null ? VerdictToolChoice.AUTO : toolChoice;
        }
    }

    /**
     * Per-step limits.
     *
     * @param maxModelCalls the most model calls one step may make; defaults to
     *                      {@value #DEFAULT_MAX_MODEL_CALLS}. A step whose tool loop goes
     *                      past it is stopped and fails. A safety net against a model that
     *                      repeats tool calls until the context fills up; legitimate steps
     *                      in the demo suites need at most about 13
     */
    public record Step(@DefaultValue("25") int maxModelCalls) {

        /** The default {@link #maxModelCalls()}. */
        public static final int DEFAULT_MAX_MODEL_CALLS = 25;

        public Step {
            if (maxModelCalls <= 0) {
                throw new IllegalArgumentException(
                        "inquisitor.harness.step.max-model-calls must be positive: " + maxModelCalls);
            }
        }
    }

    /**
     * Harness logging settings.
     *
     * @param format presentation format used by the semantic harness loggers
     */
    public record Logging(
            @DefaultValue("plain") HarnessLoggingFormat format) {

        public Logging {
            format = format == null ? HarnessLoggingFormat.PLAIN : format;
        }
    }

    /**
     * An additional HTTP endpoint.
     *
     * @param baseUrl        base URL prepended to request paths
     * @param defaultHeaders headers sent on every request to this target (e.g. auth)
     */
    public record Target(String baseUrl, Map<String, String> defaultHeaders) {
        public Target {
            defaultHeaders = defaultHeaders == null ? Map.of() : Map.copyOf(defaultHeaders);
        }
    }

    /**
     * An additional JDBC datasource.
     *
     * @param url             the JDBC URL
     * @param username        the database user
     * @param password        the database password
     * @param driverClassName the JDBC driver class, or {@code null} to let the driver
     *                        be inferred from the URL
     */
    public record Datasource(
            String url,
            String username,
            String password,
            @Nullable String driverClassName) {
    }
}
