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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.executor.StepRunner;
import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.StepVerdict;
import io.inquisitor.harness.model.ToolCallRecord;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.ai.evaluation.Evaluator;

/**
 * A {@link StepRunner} decorator that scores how well-grounded each step's verdict is.
 *
 * <p>It runs the delegate, then has an {@link Evaluator} audit the verdict against the
 * real tool-call trace from the {@link StepRun} and records the score. By default the
 * decorator is transparent to the verdict — it returns the delegate's {@link StepRun}
 * unchanged and only observes — so enabling evaluation never changes whether a step passes.
 *
 * <p>With an {@link EvaluationFailOn} other than {@code NONE}, a PASS the judge rules at or
 * worse than that threshold (e.g. CONTRADICTED) becomes a FAIL carrying the judge's findings.
 * Nothing else is ever changed: a FAIL stays a FAIL, a harness-synthesized verdict is not
 * judged, and a judge that fails or returns no category leaves the verdict alone.
 */
@Slf4j
public class EvaluationStepRunner implements StepRunner {

    private static final String SYNTHETIC_VERDICT_REASON =
            "Harness-synthesized verdict (no actor claim to audit); not evaluated.";

    private final StepRunner delegate;
    private final Evaluator evaluator;
    private final EvaluationStepRunnerCallback callback;
    private final EvaluationFailOn failOn;

    /** Creates a runner whose judge only scores ({@link EvaluationFailOn#NONE}). */
    public EvaluationStepRunner(
            StepRunner delegate,
            Evaluator evaluator,
            EvaluationStepRunnerCallback callback) {
        this(delegate, evaluator, callback, EvaluationFailOn.NONE);
    }

    public EvaluationStepRunner(
            StepRunner delegate,
            Evaluator evaluator,
            EvaluationStepRunnerCallback callback,
            EvaluationFailOn failOn) {
        this.delegate = delegate;
        this.evaluator = evaluator;
        this.callback = callback;
        this.failOn = Objects.requireNonNull(failOn, "failOn");
    }

    @Override
    public StepRun run(StepRequest request) {
        val run = delegate.run(request);

        if (run.synthetic()) {
            // The harness fabricated this verdict (empty/unparseable model response) —
            // there is no actor claim to audit, so judging it would only produce noise.
            notifyCallback("skipped", () ->
                    callback.evaluationSkipped(request, run, SYNTHETIC_VERDICT_REASON));
            return run;
        }
        notifyCallback("started", () -> callback.evaluationStarted(request, run));

        val context = run.toolCalls().isEmpty()
                ? List.<Document>of()
                : List.of(new Document(renderTrace(run.toolCalls())));
        val evaluationRequest = new EvaluationRequest(
                request.userMessage(), context, renderVerdict(run.verdict()));
        val startedNanos = System.nanoTime();
        EvaluationResponse evaluation;
        try {
            evaluation = evaluator.evaluate(evaluationRequest);
        } catch (RuntimeException e) {
            // The judge is an observer: its infrastructure failures (timeouts, transport
            // errors) must never fail the actor's step. Record the gap and move on.
            notifyCallback("failed", () -> callback.evaluationFailed(request, run, e));
            return run;
        }
        val elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);
        notifyCallback("completed", () ->
                callback.evaluationCompleted(request, run, evaluation, elapsed));

        val category = category(evaluation);
        if (run.verdict().passed() && category != null && failOn.fails(category)) {
            val overruled = overrule(run, category, evaluation.getFeedback());
            notifyCallback("overruled", () ->
                    callback.verdictOverruled(request, run, overruled, evaluation));
            return overruled;
        }
        return run;
    }

    /**
     * The actor's PASS turned into a FAIL. Not marked synthetic: there was an actor claim,
     * and the judge audited it.
     */
    private static StepRun overrule(StepRun run, EvaluationCategory category, @Nullable String feedback) {
        val findings = feedback == null || feedback.isBlank() ? "(no findings given)" : feedback;
        val reasoning = "The evaluation judge ruled the actor's PASS " + category + ": " + findings
                + " (actor's reasoning: " + run.verdict().reasoning() + ")";
        val evidence = new ArrayList<>(run.verdict().evidence());
        evidence.add("Judge (" + category + "): " + findings);
        return new StepRun(new StepVerdict(Outcome.FAIL, reasoning, evidence),
                run.toolCalls(), run.elapsed(), false);
    }

    private static @Nullable EvaluationCategory category(EvaluationResponse evaluation) {
        val metadata = evaluation.getMetadata();
        if (metadata == null || metadata.get("category") == null) {
            return null;
        }
        try {
            return EvaluationCategory.valueOf(String.valueOf(metadata.get("category")));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void notifyCallback(String event, Runnable notification) {
        try {
            notification.run();
        }
        catch (RuntimeException exception) {
            log.warn("Evaluation {} callback failed; the actor result remains unchanged",
                    event, exception);
        }
    }

    private static String renderTrace(List<ToolCallRecord> toolCalls) {
        return toolCalls.stream().map(ToolCallRecord::describe).collect(Collectors.joining("\n"));
    }

    private static String renderVerdict(StepVerdict verdict) {
        val evidence = verdict.evidence().isEmpty() ? "(none)" : String.join("\n", verdict.evidence());
        return "Outcome: " + verdict.outcome()
                + "\nReasoning: " + verdict.reasoning()
                + "\nEvidence:\n" + evidence;
    }
}
