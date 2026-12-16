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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Materialized HTTP response envelope served by a mock endpoint and stored in memoization
 * caches / cassette files.
 */
public record MockHttpResponse(
        int status,
        Map<String, String> headers,
        @Nullable JsonNode body) {

    public MockHttpResponse {
        if (status < 100 || status > 599) {
            throw new IllegalArgumentException("HTTP status must be in [100, 599], got: " + status);
        }
        Objects.requireNonNull(headers, "headers");
        headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        if (body != null && body.isNull()) {
            body = null;
        }
    }

    public static MockHttpResponse json(int status, @Nullable JsonNode body) {
        return new MockHttpResponse(status, Map.of(), body);
    }

    public static MockHttpResponse of(int status, Map<String, String> headers, @Nullable JsonNode body) {
        return new MockHttpResponse(status, headers, body);
    }

    public boolean is2xxSuccessful() {
        return status >= 200 && status < 300;
    }
}
