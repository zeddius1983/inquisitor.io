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

import static org.assertj.core.api.Assertions.assertThat;

import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;
import tools.jackson.databind.json.JsonMapper;

class StepVerdictTest {

    private final BeanOutputConverter<StepVerdict> converter = new BeanOutputConverter<>(StepVerdict.class);

    @Test
    void theSchemaSentToTheModelRequiresAnOutcome() {
        // outcome is @Nullable in Java (raw model output may omit it), but the model must
        // be told to always send it.
        val schema = JsonMapper.shared().readTree(converter.getJsonSchema());

        assertThat(schema.get("required").valueStream().map(node -> node.asString()))
                .containsExactlyInAnyOrder("outcome", "reasoning", "evidence");
    }

    @Test
    void aVerdictWithoutAnOutcomeStillParses() {
        // The runner turns it into a synthetic FAIL that keeps the evidence (#26), so
        // parsing must not reject it.
        val verdict = converter.convert("{\"reasoning\": \"looks fine\", \"evidence\": [\"GET /x -> 200\"]}");

        assertThat(verdict.outcome()).isNull();
        assertThat(verdict.evidence()).containsExactly("GET /x -> 200");
    }
}
