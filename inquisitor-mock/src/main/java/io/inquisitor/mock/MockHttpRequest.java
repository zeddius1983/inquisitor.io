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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * Normalized inbound HTTP request received by a {@link MockUpstream}.
 */
public record MockHttpRequest(
        String method,
        String path,
        Map<String, String> pathVariables,
        Map<String, List<String>> queryParams,
        Map<String, List<String>> headers,
        @Nullable String body) {

    public MockHttpRequest {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(pathVariables, "pathVariables");
        Objects.requireNonNull(queryParams, "queryParams");
        Objects.requireNonNull(headers, "headers");

        method = method.strip().toUpperCase(Locale.ROOT);
        pathVariables = Collections.unmodifiableMap(new LinkedHashMap<>(pathVariables));
        queryParams = immutableMultimap(queryParams, false);
        headers = immutableMultimap(headers, true);
    }

    private static Map<String, List<String>> immutableMultimap(
            Map<String, List<String>> input, boolean lowercaseKeys) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        input.forEach((k, values) -> {
            val key = lowercaseKeys ? k.toLowerCase(Locale.ROOT) : k;
            copy.merge(key, List.copyOf(values), (existing, added) -> {
                val combined = new ArrayList<String>(existing.size() + added.size());
                combined.addAll(existing);
                combined.addAll(added);
                return List.copyOf(combined);
            });
        });
        return Collections.unmodifiableMap(copy);
    }
}
