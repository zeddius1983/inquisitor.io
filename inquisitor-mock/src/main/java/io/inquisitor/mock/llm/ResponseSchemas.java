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

package io.inquisitor.mock.llm;

import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * Generates and caches JSON Schemas for endpoint 2xx response types, used both in mock LLM
 * prompts and in deterministic cassette contract fingerprints (even in offline replay-only
 * mode where no LLM is configured).
 */
public final class ResponseSchemas {

    private static final ConcurrentHashMap<Class<?>, String> CACHE = new ConcurrentHashMap<>();

    private ResponseSchemas() {
    }

    public static @Nullable String schemaFor(@Nullable Class<?> responseType) {
        if (responseType == null || responseType == Void.class || responseType == void.class) {
            return null;
        }
        return CACHE.computeIfAbsent(responseType, type -> new BeanOutputConverter<>(type).getJsonSchema());
    }
}
