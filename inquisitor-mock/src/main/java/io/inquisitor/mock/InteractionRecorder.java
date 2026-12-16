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

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jspecify.annotations.Nullable;

/**
 * Thread-safe spy ledger recording every inbound HTTP call handled by the mock servers.
 */
public class InteractionRecorder {

    private final List<RecordedInteraction> entries = new CopyOnWriteArrayList<>();

    public void record(RecordedInteraction interaction) {
        entries.add(Objects.requireNonNull(interaction, "interaction"));
    }

    /** Immutable snapshot of all recorded interactions in arrival order. */
    public List<RecordedInteraction> interactions() {
        return List.copyOf(entries);
    }

    /**
     * Filters recorded interactions by optional {@code upstream}, HTTP {@code method},
     * and {@code pathPrefix}. Blank filter arguments are treated as wildcards.
     */
    public List<RecordedInteraction> find(
            @Nullable String upstream,
            @Nullable String method,
            @Nullable String pathPrefix) {
        String wantedUpstream = normalizeFilter(upstream);
        String wantedMethod = normalizeFilter(method);
        String wantedPrefix = normalizeFilter(pathPrefix);

        return entries.stream()
                .filter(entry -> wantedUpstream == null
                        || entry.upstream().equalsIgnoreCase(wantedUpstream))
                .filter(entry -> wantedMethod == null
                        || entry.method().equalsIgnoreCase(wantedMethod.toUpperCase(Locale.ROOT)))
                .filter(entry -> wantedPrefix == null
                        || entry.path().startsWith(wantedPrefix))
                .toList();
    }

    /** Clears all recorded interactions (used at scenario boundaries). */
    public void clear() {
        entries.clear();
    }

    public void clearUpstream(String upstream) {
        Objects.requireNonNull(upstream, "upstream");
        entries.removeIf(entry -> entry.upstream().equalsIgnoreCase(upstream.strip()));
    }

    private static @Nullable String normalizeFilter(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
