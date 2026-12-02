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
package io.inquisitor.harness.tool;

import java.util.Arrays;
import java.util.List;

import io.inquisitor.harness.model.Outcome;
import io.inquisitor.harness.model.StepVerdict;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The verdict tool: the model calls it to end a step with its verdict, instead of
 * answering in plain text. Used only in verdict-tool mode, where every turn of a step
 * is then a tool call and finishing the step is a choice of tool.
 *
 * <p>{@code returnDirect} ends Spring AI's tool-calling loop as soon as the model calls
 * it (when it is the only tool called in that turn). The verdict reaches the runner
 * through the per-step {@link VerdictSubmissions} in the {@link ToolContext}
 * ({@link TraceKeys#VERDICTS}), not through the returned text.
 *
 * <p>Not registered as a {@code ToolCallback} bean: the runner adds it to each step's
 * request, so the evaluation module neither records nor judges it.
 */
public class SubmitVerdictTool {

    /** The tool's name, as the model sees it. */
    public static final String NAME = "submitVerdict";

    /** What the tool returns; never sent back to the model when it ends the loop. */
    public static final String ACKNOWLEDGEMENT = "Verdict recorded. The step is complete.";

    @Tool(name = NAME, returnDirect = true,
            description = "Submit the step's verdict once you have verified every expectation "
                    + "against the actual tool responses of this step. This ends the step: "
                    + "call it exactly once, after all other tool calls, and never answer in "
                    + "plain text instead.")
    public String submitVerdict(
            @ToolParam(description = "PASS only if every expectation of the step holds, otherwise FAIL")
            Outcome outcome,
            @ToolParam(description = "a concise explanation of the verdict, based on the actual "
                    + "tool responses of this step")
            String reasoning,
            @ToolParam(required = false, description = "the tool responses you relied on, one per "
                    + "line (e.g. GET /accounts/42 -> HTTP 200, balance 500.00)")
            @Nullable String evidence,
            ToolContext toolContext) {
        val verdict = new StepVerdict(outcome, reasoning, lines(evidence));
        if (toolContext.getContext().get(TraceKeys.VERDICTS) instanceof VerdictSubmissions submissions) {
            submissions.add(verdict);
        }
        return ACKNOWLEDGEMENT;
    }

    private static List<String> lines(@Nullable String evidence) {
        if (evidence == null) {
            return List.of();
        }
        return Arrays.stream(evidence.split("\\R"))
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
    }
}
