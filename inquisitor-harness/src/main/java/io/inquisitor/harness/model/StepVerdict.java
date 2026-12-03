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

package io.inquisitor.harness.model;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * The LLM's structured judgement for a step: the {@link Outcome}, its reasoning,
 * and the tool responses it relied on as evidence.
 *
 * <p>Instances are deserialized from model output, so {@code outcome} may be
 * {@code null} when the model omits it; {@code LlmStepRunner} replaces such a verdict
 * with a synthetic FAIL before it reaches callers. A missing {@code reasoning} or
 * {@code evidence} is normalized to an empty value.
 *
 * @param outcome   PASS or FAIL; {@code null} only for a raw, unvalidated model response
 * @param reasoning a short explanation of the verdict
 * @param evidence  references to the tool responses that justify it
 */
public record StepVerdict(
        // Required in the JSON schema the model is asked to follow, although nullable in Java:
        // @Nullable alone makes the schema generator mark it optional, and models then omit it.
        // @Schema affects only the schema, so a reply without an outcome still parses and
        // becomes a synthetic FAIL that keeps its evidence.
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) @Nullable Outcome outcome,
        String reasoning,
        List<String> evidence) {

    public StepVerdict(@Nullable Outcome outcome, @Nullable String reasoning,
            @Nullable List<String> evidence) {
        this.outcome = outcome;
        this.reasoning = reasoning == null ? "" : reasoning;
        this.evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public boolean passed() {
        return outcome == Outcome.PASS;
    }
}
