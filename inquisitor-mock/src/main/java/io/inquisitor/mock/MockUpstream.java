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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * Declares a named upstream HTTP dependency simulated by {@code inquisitor-mock}.
 *
 * <p>Each {@code MockUpstream} runs on its own ephemeral localhost port and optionally
 * binds its resolved base URL to a Spring configuration property (e.g.
 * {@code "demo.fx.base-url"}) via {@link Builder#bindUrlTo(String)}.
 */
public record MockUpstream(
        String name,
        @Nullable String targetProperty,
        List<MockEndpoint> endpoints) {

    public MockUpstream {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(endpoints, "endpoints");

        String strippedName = name.strip();
        if (strippedName.isEmpty()) {
            throw new IllegalArgumentException("Upstream name must not be blank");
        }
        if (targetProperty != null) {
            String strippedProp = targetProperty.strip();
            targetProperty = strippedProp.isEmpty() ? null : strippedProp;
        }
        if (endpoints.isEmpty()) {
            throw new IllegalArgumentException("Upstream '" + strippedName + "' must declare at least one endpoint");
        }

        name = strippedName;
        endpoints = List.copyOf(endpoints);
    }

    /** The Spring Environment property to bind this upstream's base URL to, if configured. */
    public Optional<String> boundProperty() {
        return Optional.ofNullable(targetProperty);
    }

    public static Builder http(String name) {
        return new Builder(name);
    }

    public static final class Builder {

        private final String name;
        private @Nullable String targetProperty;
        private final List<MockEndpoint> endpoints = new ArrayList<>();

        private Builder(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        /** Publishes this upstream's {@code http://127.0.0.1:<port>} URL to {@code propertyName}. */
        public Builder bindUrlTo(String propertyName) {
            this.targetProperty = Objects.requireNonNull(propertyName, "propertyName");
            return this;
        }

        public Builder endpoint(MockEndpoint endpoint) {
            this.endpoints.add(Objects.requireNonNull(endpoint, "endpoint"));
            return this;
        }

        public Builder endpoint(String method, String pathTemplate, @Nullable Class<?> responseType, String rule) {
            return endpoint(new MockEndpoint(method, pathTemplate, responseType, rule, Set.of()));
        }

        public Builder endpoint(String method, String pathTemplate, String rule) {
            return endpoint(method, pathTemplate, null, rule);
        }

        public Builder get(String pathTemplate, Class<?> responseType, String rule) {
            return endpoint("GET", pathTemplate, responseType, rule);
        }

        public Builder get(String pathTemplate, String rule) {
            return endpoint("GET", pathTemplate, null, rule);
        }

        public Builder post(String pathTemplate, Class<?> responseType, String rule) {
            return endpoint("POST", pathTemplate, responseType, rule);
        }

        public Builder post(String pathTemplate, String rule) {
            return endpoint("POST", pathTemplate, null, rule);
        }

        public Builder put(String pathTemplate, Class<?> responseType, String rule) {
            return endpoint("PUT", pathTemplate, responseType, rule);
        }

        public Builder put(String pathTemplate, String rule) {
            return endpoint("PUT", pathTemplate, null, rule);
        }

        public Builder patch(String pathTemplate, Class<?> responseType, String rule) {
            return endpoint("PATCH", pathTemplate, responseType, rule);
        }

        public Builder delete(String pathTemplate, Class<?> responseType, String rule) {
            return endpoint("DELETE", pathTemplate, responseType, rule);
        }

        public Builder delete(String pathTemplate, String rule) {
            return endpoint("DELETE", pathTemplate, null, rule);
        }

        public MockUpstream build() {
            return new MockUpstream(name, targetProperty, endpoints);
        }
    }
}
