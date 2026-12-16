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

package io.inquisitor.mock.http;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import lombok.val;

/**
 * Lightweight {@code /rates/{base}/{quote}} path template matcher without Servlet or
 * Spring MVC dependencies.
 *
 * <p>Implements {@link Comparable} so more specific templates (more literal segments) sort
 * ahead of wildcard templates (e.g. {@code /accounts/summary} before {@code /accounts/{id}}).
 */
public final class PathTemplate implements Comparable<PathTemplate> {

    private final String rawTemplate;
    private final List<Segment> segments;
    private final int literalCount;

    private PathTemplate(String rawTemplate, List<Segment> segments, int literalCount) {
        this.rawTemplate = rawTemplate;
        this.segments = segments;
        this.literalCount = literalCount;
    }

    public static PathTemplate parse(String template) {
        Objects.requireNonNull(template, "template");
        val normalized = normalizePath(template);
        val parts = splitSegments(normalized);
        val parsed = new ArrayList<Segment>(parts.size());
        int literals = 0;

        for (val part : parts) {
            if (part.startsWith("{") && part.endsWith("}")) {
                val varName = part.substring(1, part.length() - 1).strip();
                if (varName.isEmpty() || varName.contains("{") || varName.contains("}")) {
                    throw new IllegalArgumentException("Invalid path variable in template: " + template);
                }
                parsed.add(new Segment.Variable(varName));
            } else if (part.contains("{") || part.contains("}")) {
                throw new IllegalArgumentException("Malformed path segment '" + part + "' in template: " + template);
            } else {
                parsed.add(new Segment.Literal(part));
                literals++;
            }
        }
        return new PathTemplate(normalized, List.copyOf(parsed), literals);
    }

    public String template() {
        return rawTemplate;
    }

    /**
     * Matches {@code requestPath} against this template, returning URL-decoded path
     * variable bindings when every segment matches.
     */
    public Optional<Map<String, String>> match(String requestPath) {
        Objects.requireNonNull(requestPath, "requestPath");
        val actualParts = splitSegments(normalizePath(requestPath));
        if (actualParts.size() != segments.size()) {
            return Optional.empty();
        }
        val variables = new LinkedHashMap<String, String>();
        for (int i = 0; i < segments.size(); i++) {
            val actual = decodeSegment(actualParts.get(i));
            switch (segments.get(i)) {
                case Segment.Literal literal -> {
                    if (!literal.value().equals(actual)) {
                        return Optional.empty();
                    }
                }
                case Segment.Variable variable -> variables.put(variable.name(), actual);
            }
        }
        return Optional.of(Collections.unmodifiableMap(variables));
    }

    @Override
    public int compareTo(PathTemplate other) {
        // Higher literal count wins first (sort descending by literalCount).
        int byLiterals = Integer.compare(other.literalCount, this.literalCount);
        if (byLiterals != 0) {
            return byLiterals;
        }
        int bySegmentCount = Integer.compare(other.segments.size(), this.segments.size());
        if (bySegmentCount != 0) {
            return bySegmentCount;
        }
        return this.rawTemplate.compareTo(other.rawTemplate);
    }

    private static String normalizePath(String raw) {
        val stripped = raw.strip();
        if (stripped.isEmpty() || "/".equals(stripped)) {
            return "/";
        }
        val withSlash = stripped.startsWith("/") ? stripped : "/" + stripped;
        return withSlash.length() > 1 && withSlash.endsWith("/")
                ? withSlash.substring(0, withSlash.length() - 1)
                : withSlash;
    }

    private static List<String> splitSegments(String normalizedPath) {
        if ("/".equals(normalizedPath)) {
            return List.of();
        }
        val parts = normalizedPath.substring(1).split("/", -1);
        val result = new ArrayList<String>(parts.length);
        for (val part : parts) {
            result.add(part);
        }
        return result;
    }

    private static String decodeSegment(String segment) {
        // Preserve '+' literally in URL path segments (unlike form query decoding where '+' means space).
        val safePlus = segment.replace("+", "%2B");
        return URLDecoder.decode(safePlus, StandardCharsets.UTF_8);
    }

    private sealed interface Segment permits Segment.Literal, Segment.Variable {
        record Literal(String value) implements Segment {
        }

        record Variable(String name) implements Segment {
        }
    }
}
