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
import java.util.concurrent.ConcurrentHashMap;

import io.inquisitor.mock.MockHttpResponse;
import lombok.val;

/**
 * Thread-safe in-memory {@link MemoStore} for session-scoped response stability.
 */
public class InMemoryMemoStore implements MemoStore {

    private final ConcurrentHashMap<String, StoredEntry> entries = new ConcurrentHashMap<>();

    @Override
    public MemoLookup lookup(MemoKey key) {
        Objects.requireNonNull(key, "key");
        val entry = entries.get(key.requestHash());
        if (entry == null) {
            return new MemoLookup.Miss();
        }
        if (!entry.contractFingerprint().equals(key.contractFingerprint())) {
            return new MemoLookup.Stale(
                    key.contractFingerprint(),
                    entry.contractFingerprint(),
                    "memory:" + key.upstream() + ":" + key.requestHash().substring(0, 12));
        }
        return new MemoLookup.Hit(entry.response());
    }

    @Override
    public void put(MemoKey key, MockHttpResponse response, boolean overwrite) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(response, "response");
        val entry = new StoredEntry(key.contractFingerprint(), response);
        if (overwrite) {
            entries.put(key.requestHash(), entry);
        } else {
            entries.putIfAbsent(key.requestHash(), entry);
        }
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
    }

    private record StoredEntry(String contractFingerprint, MockHttpResponse response) {
    }
}
