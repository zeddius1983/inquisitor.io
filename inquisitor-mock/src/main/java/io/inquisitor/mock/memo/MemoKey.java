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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import io.inquisitor.mock.MockEndpoint;
import io.inquisitor.mock.MockHttpRequest;
import io.inquisitor.mock.RecordedInteraction;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Canonicalized identity of an HTTP mock request plus a separate contract fingerprint of
 * the endpoint's rule and response schema.
 *
 * <p>{@link #requestHash()} identifies the request alone (ignoring random ports, header
 * order, JSON key order, and unopted headers), while {@link #contractFingerprint()} tracks
 * the rule and response schema so cassette stores can distinguish a true cache miss from a
 * stale entry whose contract changed.
 */
public record MemoKey(
        String upstream,
        String endpointId,
        String method,
        String normalizedPath,
        Map<String, String> sortedPathVariables,
        Map<String, List<String>> sortedQueryParams,
        Map<String, List<String>> matchedHeaders,
        @Nullable String canonicalBody,
        String requestHash,
        String contractFingerprint) {

    private static final JsonMapper STRICT_TREE_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    public MemoKey {
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(normalizedPath, "normalizedPath");
        Objects.requireNonNull(sortedPathVariables, "sortedPathVariables");
        Objects.requireNonNull(sortedQueryParams, "sortedQueryParams");
        Objects.requireNonNull(matchedHeaders, "matchedHeaders");
        Objects.requireNonNull(requestHash, "requestHash");
        Objects.requireNonNull(contractFingerprint, "contractFingerprint");

        sortedPathVariables = Collections.unmodifiableMap(new LinkedHashMap<>(sortedPathVariables));
        sortedQueryParams = Collections.unmodifiableMap(new LinkedHashMap<>(sortedQueryParams));
        matchedHeaders = Collections.unmodifiableMap(new LinkedHashMap<>(matchedHeaders));
    }

    public static MemoKey from(
            String upstream,
            MockEndpoint endpoint,
            MockHttpRequest request,
            @Nullable String responseSchemaJson,
            JsonMapper jsonMapper) {
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(jsonMapper, "jsonMapper");

        val normalizedUpstream = upstream.strip();
        val normalizedMethod = request.method().strip().toUpperCase(Locale.ROOT);
        val normalizedPath = normalizePath(request.path());
        val sortedPathVars = new TreeMap<>(request.pathVariables());
        val sortedQuery = sortMultimap(request.queryParams());
        val relevantHeaders = extractRelevantHeaders(endpoint, request.headers());
        val canonicalBody = canonicalizeBody(request.body(), jsonMapper);

        val requestPayload = serializeCanonicalJson(
                jsonMapper,
                List.of(
                        normalizedUpstream,
                        endpoint.id(),
                        normalizedMethod,
                        normalizedPath,
                        sortedPathVars,
                        sortedQuery,
                        relevantHeaders,
                        canonicalBody == null ? Map.of("nullBody", true) : Map.of("body", canonicalBody)));

        val normalizedSchema = responseSchemaJson == null
                ? "<untyped>"
                : canonicalizeJsonOrRaw(responseSchemaJson, jsonMapper);
        val contractPayload = serializeCanonicalJson(
                jsonMapper,
                List.of(
                        normalizeWhitespaceLines(endpoint.rule()),
                        endpoint.responseType() == null ? "<none>" : endpoint.responseType().getName(),
                        normalizedSchema));

        return new MemoKey(
                normalizedUpstream,
                endpoint.id(),
                normalizedMethod,
                normalizedPath,
                sortedPathVars,
                sortedQuery,
                relevantHeaders,
                canonicalBody,
                sha256Hex(requestPayload),
                sha256Hex(contractPayload));
    }

    private static String serializeCanonicalJson(JsonMapper jsonMapper, Object structuredValue) {
        try {
            return jsonMapper.writeValueAsString(structuredValue);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize canonical memo key payload", e);
        }
    }

    static String normalizePath(String rawPath) {
        val stripped = rawPath.strip();
        if (stripped.isEmpty() || "/".equals(stripped)) {
            return "/";
        }
        val withSlash = stripped.startsWith("/") ? stripped : "/" + stripped;
        return withSlash.length() > 1 && withSlash.endsWith("/")
                ? withSlash.substring(0, withSlash.length() - 1)
                : withSlash;
    }

    private static Map<String, List<String>> sortMultimap(Map<String, List<String>> input) {
        val sorted = new TreeMap<String, List<String>>();
        input.forEach((k, values) -> sorted.put(k, List.copyOf(values)));
        return sorted;
    }

    private static Map<String, List<String>> extractRelevantHeaders(
            MockEndpoint endpoint, Map<String, List<String>> requestHeaders) {
        if (endpoint.matchHeaders().isEmpty()) {
            return Map.of();
        }
        val sorted = new TreeMap<String, List<String>>();
        for (val headerName : endpoint.matchHeaders()) {
            val lower = headerName.toLowerCase(Locale.ROOT);
            val values = requestHeaders.get(lower);
            if (values != null && !values.isEmpty()) {
                val safeValues = RecordedInteraction.isSensitiveHeader(lower)
                        ? values.stream().map(v -> "sha256:" + sha256Hex(v).substring(0, 16)).toList()
                        : List.copyOf(values);
                sorted.put(lower, safeValues);
            }
        }
        return sorted;
    }

    private static @Nullable String canonicalizeBody(@Nullable String body, JsonMapper jsonMapper) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        if (body.strip().isEmpty()) {
            // Preserve whitespace-only text bodies verbatim rather than collapsing to null.
            return body;
        }
        return canonicalizeJsonOrRaw(body, jsonMapper);
    }

    private static String canonicalizeJsonOrRaw(String text, JsonMapper jsonMapper) {
        val stripped = text.strip();
        if (stripped.isEmpty()) {
            return text;
        }
        try {
            val tree = STRICT_TREE_MAPPER.readTree(stripped);
            val sorted = sortJsonKeys(tree, STRICT_TREE_MAPPER);
            return STRICT_TREE_MAPPER.writeValueAsString(sorted);
        } catch (JacksonException ignored) {
            return text;
        }
    }

    private static JsonNode sortJsonKeys(JsonNode node, JsonMapper jsonMapper) {
        if (node instanceof ObjectNode objectNode) {
            val sortedObj = jsonMapper.createObjectNode();
            val fieldNames = new TreeMap<String, JsonNode>();
            for (val property : objectNode.properties()) {
                fieldNames.put(property.getKey(), sortJsonKeys(property.getValue(), jsonMapper));
            }
            fieldNames.forEach(sortedObj::set);
            return sortedObj;
        }
        if (node instanceof ArrayNode arrayNode) {
            val sortedArr = jsonMapper.createArrayNode();
            for (val element : arrayNode) {
                sortedArr.add(sortJsonKeys(element, jsonMapper));
            }
            return sortedArr;
        }
        return node;
    }

    private static String normalizeWhitespaceLines(String rule) {
        return rule.strip().replace("\r\n", "\n");
    }

    static String sha256Hex(String input) {
        try {
            val digest = MessageDigest.getInstance("SHA-256");
            val bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
