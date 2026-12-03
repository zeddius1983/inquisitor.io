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
package io.inquisitor.harness.evaluation.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import io.inquisitor.harness.evaluation.StepEvaluationRecord;
import io.inquisitor.harness.model.Outcome;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A step whose PASS the judge overruled ({@code inquisitor.harness.evaluation.fail-on}). */
class OverruledStepReportTest {

    private static final String SOURCE = "classpath:scenarios/explicit/transfer.md";

    @TempDir
    Path dir;

    private static StepEvaluationRecord overruled(Outcome expected) {
        return StepEvaluationRecord.builder()
                .scenario("Transfer").scenarioSource(SOURCE).expectedOutcome(expected)
                .stepIndex(1).stepCount(1).stepTitle("Verify balances")
                .outcome(Outcome.PASS).reasoning("Carol has 1250").evidence(List.of())
                .toolCalls(List.of()).elapsedMillis(10)
                .score(0.0).category("CONTRADICTED").feedback("no GET call in the trace")
                .overruled(true)
                .build();
    }

    private static EvaluationReport report(Outcome expected) {
        return EvaluationReport.of(Instant.parse("2026-12-03T12:00:00Z"), Duration.ofMinutes(1),
                null, null, List.of(overruled(expected)));
    }

    @Test
    void theOverruledStepCountsAsTheFailItBecame() {
        // Expected PASS: the step failed, so the scenario failed, as JUnit saw it.
        assertThat(report(Outcome.PASS).totals().scenariosPassed()).isZero();
        // Expected FAIL: the overrule is a detection, not a missed one.
        assertThat(report(Outcome.FAIL).totals().scenariosPassed()).isEqualTo(1);
    }

    @Test
    void markdownMarksTheOverrule() {
        assertThat(new MarkdownReportRenderer().renderMarkdown(report(Outcome.PASS)))
                .contains("- Actor verdict: PASS — Carol has 1250")
                .contains("**Overruled by the judge:** the step failed.");
    }

    @Test
    void htmlShowsTheFailAndTheActorsPass() throws IOException {
        val pages = new HtmlReportRenderer().render(report(Outcome.PASS), dir);

        val scenarioPage = pages.stream().filter(page -> page.toString().contains("scenarios")).findFirst();
        assertThat(scenarioPage).isPresent();
        assertThat(Files.readString(scenarioPage.get()))
                .contains("<span class=\"bad\">FAIL</span> <span class=\"dim\">(actor PASS, overruled)</span>")
                .contains("Overruled by the judge:</b> the step failed.");
    }

    @Test
    void jsonCarriesTheFlag() throws IOException {
        val files = new JsonReportRenderer().render(report(Outcome.PASS), dir);

        assertThat(Files.readString(files.getFirst())).containsPattern("\"overruled\"\\s*:\\s*true");
    }
}
