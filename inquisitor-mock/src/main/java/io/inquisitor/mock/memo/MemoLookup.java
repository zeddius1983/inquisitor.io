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

package io.inquisitor.mock.memo;

import java.util.Objects;

import io.inquisitor.mock.MockHttpResponse;

/**
 * Outcome of looking up a {@link MemoKey} in a {@link MemoStore}.
 */
public sealed interface MemoLookup
        permits MemoLookup.Hit, MemoLookup.Miss, MemoLookup.Stale {

    /** Matching entry found with a current contract fingerprint. */
    record Hit(MockHttpResponse response) implements MemoLookup {
        public Hit {
            Objects.requireNonNull(response, "response");
        }
    }

    /** No entry exists for the canonical request. */
    record Miss() implements MemoLookup {
    }

    /**
     * An entry exists for the canonical request, but its rule or response schema
     * fingerprint no longer matches the current endpoint contract.
     */
    record Stale(
            String expectedFingerprint,
            String recordedFingerprint,
            String location) implements MemoLookup {
        public Stale {
            Objects.requireNonNull(expectedFingerprint, "expectedFingerprint");
            Objects.requireNonNull(recordedFingerprint, "recordedFingerprint");
            Objects.requireNonNull(location, "location");
        }
    }
}
