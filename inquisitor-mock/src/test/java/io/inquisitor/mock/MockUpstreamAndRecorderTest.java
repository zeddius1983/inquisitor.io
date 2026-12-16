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

package io.inquisitor.mock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;

import lombok.val;
import org.junit.jupiter.api.Test;

class MockUpstreamAndRecorderTest {

    @Test
    void fluentBuilderNormalizesEndpointsAndValidatesInvariants() {
        val upstream = MockUpstream.http(" fx ")
                .bindUrlTo(" demo.fx.base-url ")
                .get("rates/{base}/{quote}/", "Return FX rate")
                .build();

        assertThat(upstream.name()).isEqualTo("fx");
        assertThat(upstream.boundProperty()).contains("demo.fx.base-url");
        assertThat(upstream.endpoints()).hasSize(1);
        assertThat(upstream.endpoints().getFirst().id()).isEqualTo("GET /rates/{base}/{quote}");

        assertThatThrownBy(() -> MockUpstream.http("empty").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one endpoint");
    }

    @Test
    void interactionRecorderFiltersByUpstreamMethodAndPathPrefix() {
        val recorder = new InteractionRecorder();
        val fxGet = new RecordedInteraction(
                "fx", "GET", "/rates/USD/EUR", Map.of(), Map.of(), null,
                200, null, InteractionSource.GENERATED, Instant.now());
        val compliancePost = new RecordedInteraction(
                "compliance", "POST", "/reports/large-transfer", Map.of(), Map.of(), "{}",
                201, null, InteractionSource.MEMO_HIT, Instant.now());

        recorder.record(fxGet);
        recorder.record(compliancePost);

        assertThat(recorder.find(null, null, null)).containsExactly(fxGet, compliancePost);
        assertThat(recorder.find("compliance", "post", "/reports")).containsExactly(compliancePost);
        assertThat(recorder.find("fx", "POST", null)).isEmpty();

        recorder.clearUpstream("fx");
        assertThat(recorder.interactions()).containsExactly(compliancePost);

        recorder.clear();
        assertThat(recorder.interactions()).isEmpty();
    }
}
