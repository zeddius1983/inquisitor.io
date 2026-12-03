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
package io.inquisitor.harness.config;

/** How the actor model reports a step's verdict. */
public enum VerdictMode {

    /** The step ends with a plain-text JSON verdict in the format given in the prompt. */
    STRUCTURED_OUTPUT,

    /**
     * The step ends with a call to the verdict tool ({@code submitVerdict}). The starter's
     * default ({@code inquisitor.harness.verdict.mode}).
     */
    TOOL
}
