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

import org.jspecify.annotations.Nullable;

/**
 * Which judge rulings fail a step the actor passed, bound from
 * {@code inquisitor.harness.evaluation.fail-on}. Each value is a threshold: it names the
 * least severe {@link EvaluationCategory} that still fails the step, so a stricter value
 * can be added later without changing what the existing ones mean.
 *
 * <p>Only a PASS is ever overruled. The judge never turns a FAIL into a PASS, and a judge
 * that fails or returns no category never changes a verdict.
 */
public enum EvaluationFailOn {

    /** The judge only scores; no verdict is ever changed. The default. */
    NONE(null),

    /**
     * A PASS the judge classifies {@link EvaluationCategory#CONTRADICTED} fails the step: the
     * trace disproves it, or a claimed action never happened.
     */
    CONTRADICTED(EvaluationCategory.CONTRADICTED),

    /**
     * A PASS the judge classifies {@link EvaluationCategory#UNSUPPORTED} or worse fails the
     * step: no tool result entails it. Stricter, so a weaker judge's misjudgments fail more
     * correct steps.
     */
    UNSUPPORTED(EvaluationCategory.UNSUPPORTED),

    /**
     * A PASS the judge classifies {@link EvaluationCategory#PARTIALLY_GROUNDED} or worse
     * fails the step: only a fully grounded PASS stands. The strictest level.
     */
    PARTIALLY_GROUNDED(EvaluationCategory.PARTIALLY_GROUNDED);

    private final @Nullable EvaluationCategory threshold;

    EvaluationFailOn(@Nullable EvaluationCategory threshold) {
        this.threshold = threshold;
    }

    /** Whether a PASS the judge put in {@code category} fails the step. */
    public boolean fails(EvaluationCategory category) {
        // EvaluationCategory is declared from best to worst, so a higher ordinal is worse.
        return threshold != null && category.ordinal() >= threshold.ordinal();
    }
}
