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

import org.jspecify.annotations.Nullable;

/**
 * Builds the results a harness tool returns when it rejects or can't complete a call.
 *
 * <p>A tool error is returned to the model as data, like an HTTP 4xx, so the model can
 * correct its arguments and call again within the step. It always starts with
 * {@link #PREFIX}, which the harness system prompt tells the model to recognise: a tool
 * error is not a response from the application under test.
 */
public final class ToolErrors {

    /** The start of every tool error. */
    public static final String PREFIX = "Tool error: ";

    private ToolErrors() {
    }

    /**
     * A rejected call: {@code "Tool error: <problem>. <notDone> <fix>"}.
     *
     * @param problem what is wrong with the arguments, without a closing period
     * @param notDone what didn't happen, e.g. "The request was not sent."
     * @param fix     how to call again, e.g. "Call httpRequest again with ..."
     */
    static String rejected(String problem, String notDone, String fix) {
        return PREFIX + problem + ". " + notDone + " " + fix;
    }

    /** A call that failed inside the tool with an unexpected exception. */
    static String unexpected(String tool, RuntimeException exception) {
        return PREFIX + tool + " failed unexpectedly: " + describe(exception)
                + ". Check the arguments and call it again.";
    }

    /** The exception's type and message, or only its type when it has no message. */
    public static String describe(Throwable exception) {
        @Nullable String message = exception.getMessage();
        return message == null || message.isBlank()
                ? exception.getClass().getSimpleName()
                : exception.getClass().getSimpleName() + ": " + message;
    }

    /** An exception message ready to be a {@code problem}: stripped, without a closing period. */
    static String withoutPeriod(@Nullable String message, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        String stripped = message.strip();
        return stripped.endsWith(".") ? stripped.substring(0, stripped.length() - 1) : stripped;
    }

    /** Whether a value the model sent is missing: absent, or only whitespace. */
    static boolean isMissing(@Nullable String value) {
        return value == null || value.isBlank();
    }
}
