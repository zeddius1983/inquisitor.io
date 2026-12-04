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
package io.inquisitor.harness.executor;

import static org.assertj.core.api.Assertions.assertThat;

import io.inquisitor.harness.config.VerdictMode;
import io.inquisitor.harness.tool.ToolErrors;
import lombok.val;
import org.junit.jupiter.api.Test;

class HarnessSystemPromptTest {

    @Test
    void selectsThePromptForTheVerdictMode() {
        assertThat(HarnessSystemPrompt.text(VerdictMode.STRUCTURED_OUTPUT)).isSameAs(HarnessSystemPrompt.TEXT);
        assertThat(HarnessSystemPrompt.text(VerdictMode.TOOL)).isSameAs(HarnessSystemPrompt.TOOL_MODE_TEXT);
    }

    @Test
    void toolModeReplacesOnlyTheVerdictInstructions() {
        // Both replaced passages must have matched; otherwise the tool-mode prompt would
        // silently still ask for a plain-text verdict.
        assertThat(HarnessSystemPrompt.TOOL_MODE_TEXT)
                .doesNotContain("Return a verdict")
                .doesNotContain("in the evidence field")
                .contains("3. Call the submitVerdict tool to end the step")
                .contains("as the evidence of submitVerdict")
                // The shared instructions are unchanged.
                .contains("Tool usage rules:")
                .contains("Never invent results");
    }

    @Test
    void bothModesTellTheModelToRetryAfterAToolError() {
        for (val mode : VerdictMode.values()) {
            assertThat(HarnessSystemPrompt.text(mode))
                    .contains("starts with \"" + ToolErrors.PREFIX.substring(0, ToolErrors.PREFIX.indexOf(':')) + "\"")
                    .contains("call the tool again")
                    .contains("evidence for or against an expectation");
        }
    }
}
