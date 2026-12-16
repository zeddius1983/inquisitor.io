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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.inquisitor.mock.MockException;
import io.inquisitor.mock.MockHttpResponse;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * File-backed {@link MemoStore} that persists materialized HTTP responses as human-readable
 * JSON cassette files organized per upstream under a root directory.
 *
 * <p>Cassette filenames combine a readable request slug with a 12-hex-char SHA-256 request
 * hash suffix (e.g. {@code fx/GET-rates-USD-EUR-4f8b91c2a0d1.json}), so diffs in version
 * control are easy to inspect while hash collisions are avoided.
 */
public class FileCassetteMemoStore implements MemoStore {

    private final Path rootDirectory;
    private final JsonMapper jsonMapper;

    public FileCassetteMemoStore(Path rootDirectory) {
        this(rootDirectory, defaultMapper());
    }

    public FileCassetteMemoStore(Path rootDirectory, JsonMapper jsonMapper) {
        this.rootDirectory = Objects.requireNonNull(rootDirectory, "rootDirectory");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public Path rootDirectory() {
        return rootDirectory;
    }

    @Override
    public MemoLookup lookup(MemoKey key) {
        Objects.requireNonNull(key, "key");
        val file = cassettePath(key);
        if (!Files.exists(file)) {
            return new MemoLookup.Miss();
        }
        try {
            val content = Files.readString(file, StandardCharsets.UTF_8);
            val entry = jsonMapper.readValue(content, CassetteDocument.class);
            if (!entry.contractFingerprint().equals(key.contractFingerprint())) {
                return new MemoLookup.Stale(
                        key.contractFingerprint(),
                        entry.contractFingerprint(),
                        file.toString());
            }
            val headers = entry.response().headers() == null ? Map.<String, String>of() : entry.response().headers();
            return new MemoLookup.Hit(new MockHttpResponse(
                    entry.response().status(),
                    headers,
                    entry.response().body()));
        } catch (IOException | JacksonException e) {
            throw new MockException("Failed to read mock cassette file " + file, e);
        }
    }

    @Override
    public void put(MemoKey key, MockHttpResponse response, boolean overwrite) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(response, "response");

        val target = cassettePath(key);
        if (!overwrite && Files.exists(target)) {
            return;
        }
        val parent = target.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            val document = new CassetteDocument(
                    key.upstream(),
                    key.endpointId(),
                    key.method(),
                    key.normalizedPath(),
                    key.sortedPathVariables(),
                    key.sortedQueryParams(),
                    key.matchedHeaders(),
                    key.canonicalBody(),
                    key.requestHash(),
                    key.contractFingerprint(),
                    Instant.now().toString(),
                    new ResponseDocument(response.status(), response.headers(), response.body()));
            val json = jsonMapper.writeValueAsString(document) + "\n";

            val tempFile = Files.createTempFile(
                    parent != null ? parent : rootDirectory,
                    ".cassette-",
                    ".tmp");
            try {
                Files.writeString(tempFile, json, StandardCharsets.UTF_8);
                moveIntoPlace(tempFile, target, overwrite);
            } finally {
                Files.deleteIfExists(tempFile);
            }
        } catch (IOException | JacksonException e) {
            throw new MockException("Failed to write mock cassette file " + target, e);
        }
    }

    public Path cassettePath(MemoKey key) {
        val upstreamDir = sanitizeSegment(key.upstream(), 40);
        val pathSlug = sanitizePath(key.normalizedPath(), 48);
        val shortHash = key.requestHash().substring(0, 12);
        val fileName = key.method() + "-" + pathSlug + "-" + shortHash + ".json";
        return rootDirectory.resolve(upstreamDir).resolve(fileName);
    }

    private static void moveIntoPlace(Path tempFile, Path target, boolean overwrite) throws IOException {
        if (!overwrite && Files.exists(target)) {
            return;
        }
        try {
            if (overwrite) {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (AtomicMoveNotSupportedException ignored) {
            if (overwrite) {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
            } else if (!Files.exists(target)) {
                Files.move(tempFile, target);
            }
        } catch (java.nio.file.FileAlreadyExistsException ignored) {
            // Concurrent writer won when overwrite == false; preserve the first cassette.
        }
    }

    private static String sanitizePath(String path, int maxLength) {
        val stripped = path.startsWith("/") ? path.substring(1) : path;
        if (stripped.isEmpty()) {
            return "root";
        }
        return sanitizeSegment(stripped.replace('/', '-'), maxLength);
    }

    private static String sanitizeSegment(String value, int maxLength) {
        val cleaned = value.replaceAll("[^A-Za-z0-9._-]+", "-")
                .replaceAll("-{2,}", "-")
                .replaceAll("(^-|-$)", "");
        val base = cleaned.isEmpty() ? "entry" : cleaned;
        return base.length() <= maxLength ? base : base.substring(0, maxLength);
    }

    private static JsonMapper defaultMapper() {
        return JsonMapper.builder()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .build();
    }

    record CassetteDocument(
            String upstream,
            String endpointId,
            String method,
            String path,
            @Nullable Map<String, String> pathVariables,
            Map<String, List<String>> queryParams,
            Map<String, List<String>> matchedHeaders,
            @Nullable String canonicalBody,
            String requestHash,
            String contractFingerprint,
            String recordedAt,
            ResponseDocument response) {
    }

    record ResponseDocument(
            int status,
            @Nullable Map<String, String> headers,
            @Nullable JsonNode body) {
    }
}
