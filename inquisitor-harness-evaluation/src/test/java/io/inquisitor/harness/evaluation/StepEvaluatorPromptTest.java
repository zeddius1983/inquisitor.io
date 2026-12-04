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

package io.inquisitor.harness.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import io.inquisitor.harness.model.ToolCallRecord;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;

class StepEvaluatorPromptTest {

    @Test
    void tellsTheJudgeThatACorrectedAttemptIsNotAContradiction() {
        val failed = new ToolCallRecord("httpRequest", "{\"method\":\"GET\",\"path\":\"/accounts?owner=Jackie%20C\"}",
                "HTTP 200 {\"totalElements\":0}", 0, Duration.ZERO);
        val retried = new ToolCallRecord("httpRequest", "{\"method\":\"GET\",\"path\":\"/accounts?owner=Jackie C\"}",
                "HTTP 200 {\"totalElements\":1}", 1, Duration.ZERO);
        val request = new EvaluationRequest("Confirm Jackie C's account exists",
                List.of(new Document(failed.describe() + "\n" + retried.describe())), "PASS: one account found");

        val prompt = StepEvaluator.buildPrompt(request);

        assertThat(prompt)
                .contains("the agent may retry")
                .contains("judge the claim against the latest relevant result")
                .contains("An earlier\nattempt the agent corrected is not a contradiction")
                .contains("a claim that relies on\nthe failed result is")
                // The judge knows the HTTP tool encodes paths itself, so the raw retry is right.
                .contains("takes raw, unencoded paths")
                .contains("the raw form\nis the correct request")
                // The trace keeps both calls, in order.
                .contains("#0 httpRequest(").contains("#1 httpRequest(");
    }
}
