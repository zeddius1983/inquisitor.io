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

/**
 * Keys for data passed to tools out-of-band through Spring AI's {@code ToolContext}.
 */
public final class TraceKeys {

    /**
     * Holds the per-call {@code List<ToolCallRecord>} ledger that a recording tool
     * callback appends to. Absent unless the runner installs it (a fresh list per step);
     * populated only when the optional evaluation module decorates the tools.
     */
    public static final String LEDGER = "inquisitor.toolCallLedger";

    /**
     * Holds the per-step {@link VerdictSubmissions} that the verdict tool
     * ({@link SubmitVerdictTool}) records into. Installed by the runner only in
     * verdict-tool mode (a fresh instance per step).
     */
    public static final String VERDICTS = "inquisitor.verdictSubmissions";

    private TraceKeys() {
    }
}
