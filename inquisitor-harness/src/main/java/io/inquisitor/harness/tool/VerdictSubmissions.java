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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.inquisitor.harness.model.StepVerdict;

/**
 * The verdicts a model submitted through {@link SubmitVerdictTool} during one step.
 * Thread-safe: tool calls may run concurrently.
 */
public final class VerdictSubmissions {

    private final List<StepVerdict> verdicts = new ArrayList<>();

    /** Records a submitted verdict. */
    public synchronized void add(StepVerdict verdict) {
        verdicts.add(verdict);
    }

    /** The last submitted verdict, which is the one that counts. */
    public synchronized Optional<StepVerdict> last() {
        return verdicts.isEmpty() ? Optional.empty() : Optional.of(verdicts.getLast());
    }

    /** How many verdicts were submitted. */
    public synchronized int count() {
        return verdicts.size();
    }
}
