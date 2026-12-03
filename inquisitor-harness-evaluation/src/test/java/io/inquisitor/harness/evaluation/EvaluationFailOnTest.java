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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.executor.StepRunner;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.Scenario;
import io.inquisitor.harness.model.Step;
import io.inquisitor.harness.model.StepVerdict;
import io.inquisitor.harness.model.ToolCallRecord;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.ai.evaluation.Evaluator;

/** {@code inquisitor.harness.evaluation.fail-on}: when the judge's ruling fails a step. */
class EvaluationFailOnTest {

    private static final Scenario SCENARIO = new Scenario("Transfer", "desc",
            List.of(new Step(1, "Verify balances", "read both accounts")), "transfer.md");

    private static final StepVerdict PASS = new StepVerdict(Outcome.PASS, "Carol has 1250",
            List.of("GET /accounts/3 -> balance 1250"));

    private static final List<ToolCallRecord> TRACE = List.of(
            new ToolCallRecord("httpRequest", "{\"path\":\"/accounts/3\"}", "HTTP 200 balance 1000", 0,
                    Duration.ofMillis(2)));

    private final StepEvaluationRecorder recorder = new StepEvaluationRecorder();
    private final List<String> events = new ArrayList<>();

    @Test
    void aContradictedPassFailsTheStepWithTheJudgesFindings() {
        val run = run(EvaluationFailOn.CONTRADICTED, actorRun(PASS, false), judge("CONTRADICTED"));

        assertThat(run.verdict().outcome()).isEqualTo(Outcome.FAIL);
        assertThat(run.verdict().reasoning())
                .contains("CONTRADICTED")
                .contains("the trace shows 1000")
                .contains("Carol has 1250");
        assertThat(run.verdict().evidence())
                .startsWith("GET /accounts/3 -> balance 1250")
                .last().asString().contains("the trace shows 1000");
        assertThat(run.toolCalls()).isEqualTo(TRACE);
        // There was an actor claim and the judge audited it: not a harness-made verdict.
        assertThat(run.synthetic()).isFalse();

        assertThat(events).containsExactly("completed", "overruled");
        assertThat(recorder.records()).singleElement().satisfies(record -> {
            assertThat(record.overruled()).isTrue();
            assertThat(record.outcome()).isEqualTo(Outcome.PASS);
            assertThat(record.effectiveOutcome()).isEqualTo(Outcome.FAIL);
            assertThat(record.category()).isEqualTo("CONTRADICTED");
        });
    }

    @Test
    void withFailOnNoneTheJudgeOnlyScores() {
        val actorRun = actorRun(PASS, false);

        val run = run(EvaluationFailOn.NONE, actorRun, judge("CONTRADICTED"));

        assertThat(run).isSameAs(actorRun);
        assertThat(events).containsExactly("completed");
        assertThat(recorder.records()).singleElement()
                .satisfies(record -> assertThat(record.overruled()).isFalse());
    }

    @ParameterizedTest
    @ValueSource(strings = {"GROUNDED", "PARTIALLY_GROUNDED", "UNSUPPORTED"})
    void aMilderRulingLeavesThePassAlone(String category) {
        val actorRun = actorRun(PASS, false);

        assertThat(run(EvaluationFailOn.CONTRADICTED, actorRun, judge(category))).isSameAs(actorRun);
        assertThat(events).doesNotContain("overruled");
    }

    @Test
    void aFailIsNeverTurnedIntoAPass() {
        val actorRun = actorRun(new StepVerdict(Outcome.FAIL, "balance is 1000", List.of()), false);

        assertThat(run(EvaluationFailOn.CONTRADICTED, actorRun, judge("CONTRADICTED"))).isSameAs(actorRun);
        assertThat(events).doesNotContain("overruled");
    }

    @Test
    void aSyntheticVerdictIsNotJudgedOrChanged() {
        val actorRun = actorRun(new StepVerdict(Outcome.FAIL, "empty response", List.of()), true);

        assertThat(run(EvaluationFailOn.CONTRADICTED, actorRun, request -> {
            throw new AssertionError("the judge must not be called");
        })).isSameAs(actorRun);
    }

    @Test
    void aFailingJudgeNeverFailsTheStep() {
        val actorRun = actorRun(PASS, false);

        assertThat(run(EvaluationFailOn.CONTRADICTED, actorRun, request -> {
            throw new IllegalStateException("judge timed out");
        })).isSameAs(actorRun);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "SOMETHING_ELSE"})
    void aRulingWithoutAKnownCategoryLeavesThePassAlone(String category) {
        val actorRun = actorRun(PASS, false);
        Evaluator judge = request -> new EvaluationResponse(false, 0.0f, "no verdict",
                category.isEmpty() ? Map.of() : Map.of("category", category));

        assertThat(run(EvaluationFailOn.CONTRADICTED, actorRun, judge)).isSameAs(actorRun);
    }

    @ParameterizedTest
    @EnumSource(EvaluationCategory.class)
    void eachThresholdFailsOnlyItsCategoryAndWorse(EvaluationCategory category) {
        assertThat(EvaluationFailOn.NONE.fails(category)).isFalse();
        assertThat(EvaluationFailOn.CONTRADICTED.fails(category))
                .isEqualTo(category == EvaluationCategory.CONTRADICTED);
        assertThat(EvaluationFailOn.UNSUPPORTED.fails(category))
                .isEqualTo(category == EvaluationCategory.UNSUPPORTED
                        || category == EvaluationCategory.CONTRADICTED);
        assertThat(EvaluationFailOn.PARTIALLY_GROUNDED.fails(category))
                .isEqualTo(category != EvaluationCategory.GROUNDED);
    }

    @ParameterizedTest
    @CsvSource({
            "UNSUPPORTED, UNSUPPORTED, true",
            "UNSUPPORTED, PARTIALLY_GROUNDED, false",
            "PARTIALLY_GROUNDED, PARTIALLY_GROUNDED, true",
            "PARTIALLY_GROUNDED, UNSUPPORTED, true",
            "PARTIALLY_GROUNDED, GROUNDED, false"})
    void stricterLevelsOverruleMilderRulings(EvaluationFailOn failOn, String category, boolean overruled) {
        val actorRun = actorRun(PASS, false);

        val run = run(failOn, actorRun, judge(category));

        assertThat(run.verdict().outcome()).isEqualTo(overruled ? Outcome.FAIL : Outcome.PASS);
        assertThat(events.contains("overruled")).isEqualTo(overruled);
        if (overruled) {
            assertThat(run.verdict().reasoning()).contains(category);
        }
    }

    private StepRun run(EvaluationFailOn failOn, StepRun actorRun, Evaluator judge) {
        val events = new EvaluationStepRunnerCallback() {
            @Override public void evaluationStarted(StepRequest request, StepRun run) { }
            @Override public void evaluationSkipped(StepRequest request, StepRun run, String reason) { }
            @Override public void evaluationFailed(StepRequest request, StepRun run, Throwable cause) { }

            @Override
            public void evaluationCompleted(StepRequest request, StepRun run, EvaluationResponse response,
                    Duration elapsed) {
                EvaluationFailOnTest.this.events.add("completed");
            }

            @Override
            public void verdictOverruled(StepRequest request, StepRun run, StepRun overruled,
                    EvaluationResponse response) {
                EvaluationFailOnTest.this.events.add("overruled");
            }
        };
        val runner = new EvaluationStepRunner(request -> actorRun, judge, recorder.andThen(events), failOn);
        return runner.run(StepRequest.of("conv", SCENARIO, SCENARIO.steps().getFirst()));
    }

    private static StepRun actorRun(StepVerdict verdict, boolean synthetic) {
        return new StepRun(verdict, TRACE, Duration.ofMillis(5), synthetic);
    }

    private static Evaluator judge(String category) {
        return request -> new EvaluationResponse(category.equals("GROUNDED"),
                (float) EvaluationCategory.valueOf(category).score(),
                "the claim says 1250, the trace shows 1000", Map.of("category", category));
    }
}
