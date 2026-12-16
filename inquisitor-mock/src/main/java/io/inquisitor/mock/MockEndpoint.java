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

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * An authored HTTP mock endpoint: method, path template (e.g. {@code /rates/{base}/{quote}}),
 * natural-language rule, optional 2xx Java response type, and any request headers relevant
 * to memoization matching.
 */
public record MockEndpoint(
        String method,
        String pathTemplate,
        @Nullable Class<?> responseType,
        String rule,
        Set<String> matchHeaders) {

    public MockEndpoint {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(pathTemplate, "pathTemplate");
        Objects.requireNonNull(rule, "rule");
        Objects.requireNonNull(matchHeaders, "matchHeaders");

        String normalizedMethod = method.strip().toUpperCase(Locale.ROOT);
        if (normalizedMethod.isEmpty()) {
            throw new IllegalArgumentException("HTTP method must not be blank");
        }
        String strippedPath = pathTemplate.strip();
        if (strippedPath.isEmpty()) {
            throw new IllegalArgumentException("Path template must not be blank");
        }
        String normalizedPath = strippedPath.startsWith("/") ? strippedPath : "/" + strippedPath;
        if (normalizedPath.length() > 1 && normalizedPath.endsWith("/")) {
            normalizedPath = normalizedPath.substring(0, normalizedPath.length() - 1);
        }
        String strippedRule = rule.strip();
        if (strippedRule.isEmpty()) {
            throw new IllegalArgumentException("Endpoint rule must not be blank");
        }

        Set<String> normalizedHeaders = new LinkedHashSet<>();
        for (String header : matchHeaders) {
            String h = Objects.requireNonNull(header, "matchHeader").strip().toLowerCase(Locale.ROOT);
            if (!h.isEmpty()) {
                normalizedHeaders.add(h);
            }
        }

        method = normalizedMethod;
        pathTemplate = normalizedPath;
        rule = strippedRule;
        matchHeaders = Set.copyOf(normalizedHeaders);
    }

    /** Stable identifier such as {@code "GET /rates/{base}/{quote}"}. */
    public String id() {
        return method + " " + pathTemplate;
    }

    public static Builder builder(String method, String pathTemplate) {
        return new Builder(method, pathTemplate);
    }

    public static final class Builder {

        private final String method;
        private final String pathTemplate;
        private @Nullable Class<?> responseType;
        private @Nullable String rule;
        private final Set<String> matchHeaders = new LinkedHashSet<>();

        private Builder(String method, String pathTemplate) {
            this.method = Objects.requireNonNull(method, "method");
            this.pathTemplate = Objects.requireNonNull(pathTemplate, "pathTemplate");
        }

        public Builder responseType(@Nullable Class<?> responseType) {
            this.responseType = responseType;
            return this;
        }

        public Builder rule(String rule) {
            this.rule = Objects.requireNonNull(rule, "rule");
            return this;
        }

        public Builder matchHeaders(String... headerNames) {
            Objects.requireNonNull(headerNames, "headerNames");
            matchHeaders.addAll(Arrays.asList(headerNames));
            return this;
        }

        public MockEndpoint build() {
            if (rule == null) {
                throw new IllegalStateException("Endpoint rule is required for " + method + " " + pathTemplate);
            }
            return new MockEndpoint(method, pathTemplate, responseType, rule, matchHeaders);
        }
    }
}
