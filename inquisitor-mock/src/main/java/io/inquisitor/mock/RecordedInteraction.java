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

package io.inquisitor.mock;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * One inbound HTTP interaction observed by a {@link MockUpstream}, with sensitive headers
 * redacted so it is safe to expose to the actor spy tool, evaluation trace, and logs.
 */
public record RecordedInteraction(
        String upstream,
        String method,
        String path,
        Map<String, List<String>> queryParams,
        Map<String, List<String>> headers,
        @Nullable String requestBody,
        int responseStatus,
        @Nullable JsonNode responseBody,
        InteractionSource source,
        Instant timestamp) {

    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "api-key");

    public static final String REDACTED = "[REDACTED]";

    public RecordedInteraction {
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(queryParams, "queryParams");
        Objects.requireNonNull(headers, "headers");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(timestamp, "timestamp");

        queryParams = copyMultimap(queryParams, false);
        headers = redactHeaders(headers);
    }

    public static boolean isSensitiveHeader(String headerName) {
        String lower = headerName.toLowerCase(Locale.ROOT);
        return SENSITIVE_HEADERS.contains(lower)
                || lower.endsWith("-token")
                || lower.endsWith("-secret");
    }

    private static Map<String, List<String>> redactHeaders(Map<String, List<String>> raw) {
        Map<String, List<String>> sanitized = new LinkedHashMap<>();
        raw.forEach((name, values) -> {
            String key = name.toLowerCase(Locale.ROOT);
            sanitized.put(key, isSensitiveHeader(key) ? List.of(REDACTED) : List.copyOf(values));
        });
        return Collections.unmodifiableMap(sanitized);
    }

    private static Map<String, List<String>> copyMultimap(
            Map<String, List<String>> input, boolean lowercaseKeys) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        input.forEach((k, v) -> copy.put(lowercaseKeys ? k.toLowerCase(Locale.ROOT) : k, List.copyOf(v)));
        return Collections.unmodifiableMap(copy);
    }
}
