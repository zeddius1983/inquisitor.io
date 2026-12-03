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

package io.inquisitor.harness.logging.markdown;

import io.inquisitor.harness.executor.StepRequest;
import io.inquisitor.harness.executor.StepRun;
import io.inquisitor.harness.logging.LlmLoggerCallback;
import io.inquisitor.harness.logging.LogDurationFormatter;
import io.inquisitor.harness.logging.ModelRegistry;
import io.inquisitor.harness.logging.ModelRole;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/** Marker-tagged Markdown actor-model diagnostics. */
@Slf4j
@RequiredArgsConstructor
public class MarkdownLlmLogger implements LlmLoggerCallback {

    private final ModelRegistry models;

    @Override
    public void stepStarted(StepRequest request) {
        val step = request.step();
        val event = MarkdownLogSupport.event(breadcrumb(request, "RUN"))
                .content("## %s%s".formatted(
                        MarkdownBreadcrumbs.headingLiteral(step.title()),
                        body(step.instruction())));
        log.info(MarkdownLogSupport.marker(), event.message());
    }

    @Override
    public void responseUnparseable(StepRequest request, Throwable cause) {
        val scenario = request.scenario();
        val step = request.step();
        log.info(MarkdownLogSupport.marker(), MarkdownLogSupport.block("""
                > **Actor response rejected — step %d/%d:** unparseable model response; treating as FAIL.
                >
                > %s
                """.formatted(step.index(), scenario.steps().size(), safeMessage(cause))));
    }

    @Override
    public void verdictSubmittedMoreThanOnce(StepRequest request, int count) {
        val scenario = request.scenario();
        val step = request.step();
        log.info(MarkdownLogSupport.marker(), MarkdownLogSupport.block("""
                > **Several verdicts — step %d/%d:** the model submitted %d verdicts; the last one counts.
                """.formatted(step.index(), scenario.steps().size(), count)));
    }

    @Override
    public void stepLoopLimitReached(StepRequest request, int limit) {
        val scenario = request.scenario();
        val step = request.step();
        log.info(MarkdownLogSupport.marker(), MarkdownLogSupport.block("""
                > **Loop limit — step %d/%d:** stopped after %d model calls without a verdict; the step fails.
                """.formatted(step.index(), scenario.steps().size(), limit)));
    }

    @Override
    public void stepCompleted(StepRequest request, StepRun run) {
        val breadcrumb = breadcrumb(request, run.verdict().outcome().name(),
                "⧖ " + LogDurationFormatter.format(run.elapsed()));
        val event = MarkdownLogSupport.event(breadcrumb)
                .section("Reasoning", MarkdownStepLogSupport.blockquote(
                        run.verdict().reasoning(), breadcrumb.length()));
        log.info(MarkdownLogSupport.marker(), event.message());
    }

    private static String safeMessage(Throwable cause) {
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    private String breadcrumb(StepRequest request, String... trailingSegments) {
        return MarkdownStepLogSupport.breadcrumb(
                request, models.actualModel(ModelRole.ACTOR), trailingSegments);
    }

    private static String body(String instruction) {
        return instruction.isBlank() ? "" : "\n\n" + instruction;
    }
}
