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

import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.prompt.ChatOptions;

/** How an {@link LlmStepRunner} obtains a step's verdict from the model. */
public sealed interface VerdictStrategy {

    /**
     * The step ends with a plain-text JSON verdict (structured output). The default for a
     * runner built without a strategy; the starter defaults to {@link VerdictTool}.
     */
    VerdictStrategy STRUCTURED_OUTPUT = new StructuredOutput();

    /**
     * The step ends with a plain-text JSON verdict, converted with Spring AI structured
     * output (format instructions are appended to the user message).
     */
    record StructuredOutput() implements VerdictStrategy {
    }

    /**
     * The step ends with a call to the verdict tool ({@code submitVerdict}), so every turn
     * of a step is a tool call.
     *
     * @param chatMemory     the scenario chat memory, used to close the verdict call with a
     *                       tool response so the conversation stays well-formed for the
     *                       next step; {@code null} when the client keeps no memory
     * @param requestOptions per-request chat options (e.g. {@code tool_choice}, parallel tool
     *                       calls), or {@code null} for none; a fresh builder per call
     */
    record VerdictTool(
            @Nullable ChatMemory chatMemory,
            @Nullable Supplier<? extends ChatOptions.Builder<?>> requestOptions)
            implements VerdictStrategy {
    }
}
