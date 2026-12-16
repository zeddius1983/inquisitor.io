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

/**
 * How a mock interaction's response was produced.
 */
public enum InteractionSource {
    /** Freshly materialized by the mock LLM on a cache miss. */
    GENERATED,
    /** Served from memory or file cassette cache without invoking an LLM. */
    MEMO_HIT,
    /** Request did not match any declared {@link MockEndpoint} on the upstream. */
    UNMATCHED_ENDPOINT,
    /** Cache missed (or cassette fingerprint was stale) when regeneration was disabled. */
    CACHE_MISS_REJECTED,
    /** The mock LLM failed to produce a valid response within the repair budget. */
    GENERATION_FAILED
}
