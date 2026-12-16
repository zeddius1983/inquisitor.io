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

import io.inquisitor.mock.MockHttpResponse;

/**
 * Storage abstraction for memoized or cassette-backed mock HTTP responses.
 */
public interface MemoStore {

    MemoLookup lookup(MemoKey key);

    /**
     * Stores {@code response} under {@code key}. When {@code overwrite} is {@code false},
     * an existing entry is preserved rather than silently overwritten.
     */
    void put(MemoKey key, MockHttpResponse response, boolean overwrite);
}
