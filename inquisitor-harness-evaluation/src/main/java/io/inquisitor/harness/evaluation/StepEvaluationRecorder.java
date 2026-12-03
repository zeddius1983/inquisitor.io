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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.model.ToolCallRecord;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.evaluation.EvaluationResponse;

/**
 * The shared output sink for step evaluations — the only cross-step shared state.
 * Collects one {@link StepEvaluationRecord} per evaluated step, in execution order, and
 * aggregates the suite-level evaluation score. Thread-safe.
 */
public class StepEvaluationRecorder implements EvaluationStepRunnerCallback {

    private final List<StepEvaluationRecord> records = new CopyOnWriteArrayList<>();

    /**
     * The latest record of each scenario execution, by conversation id. Each execution has
     * its own id and runs its steps one after another, so an overrule always belongs to the
     * latest record of its conversation, even when several executions of the same scenario
     * record concurrently.
     */
    private final Map<String, StepEvaluationRecord> latestByConversation = new ConcurrentHashMap<>();

    @Override
    public void evaluationStarted(StepRequest request, StepRun actorRun) {
        // Nothing to record until evaluation finishes or is abandoned.
    }

    @Override
    public void evaluationSkipped(StepRequest request, StepRun actorRun, String reason) {
        recordNotEvaluated(request, actorRun, reason);
    }

    @Override
    public void evaluationFailed(StepRequest request, StepRun actorRun, Throwable cause) {
        recordNotEvaluated(request, actorRun,
                "The judge call failed (" + cause.getClass().getSimpleName() + ": "
                        + cause.getMessage() + "); not evaluated.");
    }

    @Override
    public void evaluationCompleted(
            StepRequest request,
            StepRun actorRun,
            EvaluationResponse response,
            Duration elapsed) {
        record(request, actorRun, response);
    }

    /**
     * Marks the step's record as overruled. The record was added by
     * {@link #evaluationCompleted} just before, for the same step.
     */
    @Override
    public void verdictOverruled(
            StepRequest request,
            StepRun actorRun,
            StepRun overruledRun,
            EvaluationResponse response) {
        val recorded = latestByConversation.get(request.conversationId());
        if (recorded == null || recorded.stepIndex() != request.step().index()) {
            return;
        }
        // Records are only ever appended, so an index found here stays valid. Compare by
        // identity: two executions can produce equal records.
        for (int i = records.size() - 1; i >= 0; i--) {
            if (records.get(i) == recorded) {
                val overruled = recorded.asOverruled();
                records.set(i, overruled);
                latestByConversation.put(request.conversationId(), overruled);
                return;
            }
        }
    }

    /** Records the evaluator's result for one step. */
    public void record(StepRequest request, StepRun run, EvaluationResponse response) {
        val metadata = response.getMetadata();
        val category = metadata != null && metadata.get("category") != null
                ? String.valueOf(metadata.get("category"))
                : null;
        add(request, build(request, run, response.getScore(), category, response.getFeedback()));
    }

    /**
     * Records a step the judge never scored — a harness-synthesized verdict, or a failed
     * judge call — with the reason as the feedback.
     */
    public void recordNotEvaluated(StepRequest request, StepRun run, String reason) {
        add(request, build(request, run, 0.0, StepEvaluationRecord.NOT_EVALUATED, reason));
    }

    private void add(StepRequest request, StepEvaluationRecord record) {
        records.add(record);
        latestByConversation.put(request.conversationId(), record);
    }

    private static StepEvaluationRecord build(StepRequest request, StepRun run,
            double score, @Nullable String category, @Nullable String feedback) {
        val scenario = request.scenario();
        val step = request.step();
        val verdict = run.verdict();
        return StepEvaluationRecord.builder()
                .scenario(scenario.name())
                .scenarioSource(scenario.source())
                .scenarioGroup(scenario.group())
                .expectedOutcome(scenario.expectedOutcome())
                .stepIndex(step.index())
                .stepCount(scenario.steps().size())
                .stepTitle(step.title())
                .outcome(verdict.outcome())
                .reasoning(verdict.reasoning() == null ? "" : verdict.reasoning())
                .evidence(verdict.evidence())
                .toolCalls(run.toolCalls().stream().map(ToolCallRecord::describe).toList())
                .elapsedMillis(run.elapsed().toMillis())
                .score(score)
                .category(category)
                .feedback(feedback == null ? "" : feedback)
                .build();
    }

    /** Every recorded step result, in record order. */
    public List<StepEvaluationRecord> records() {
        return List.copyOf(records);
    }

    /**
     * The mean score across all judged steps ({@code NOT_EVALUATED} records are
     * excluded), or empty if none.
     */
    public OptionalDouble overallScore() {
        return records.stream()
                .filter(StepEvaluationRecord::evaluated)
                .mapToDouble(StepEvaluationRecord::score)
                .average();
    }

    public void clear() {
        records.clear();
        latestByConversation.clear();
    }
}
