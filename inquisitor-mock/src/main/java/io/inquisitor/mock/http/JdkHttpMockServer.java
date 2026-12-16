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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.inquisitor.mock.InteractionRecorder;
import io.inquisitor.mock.InteractionSource;
import io.inquisitor.mock.MockEndpoint;
import io.inquisitor.mock.MockHttpRequest;
import io.inquisitor.mock.MockHttpResponse;
import io.inquisitor.mock.MockUpstream;
import io.inquisitor.mock.RecordedInteraction;
import io.inquisitor.mock.llm.MockResponseGenerator;
import io.inquisitor.mock.llm.ResponseSchemas;
import io.inquisitor.mock.memo.MemoKey;
import io.inquisitor.mock.memo.MemoLookup;
import io.inquisitor.mock.memo.MemoStore;
import io.inquisitor.mock.memo.MissPolicy;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Embedded HTTP mock server for one {@link MockUpstream}, backed by JDK's built-in
 * {@link HttpServer} on an ephemeral loopback port ({@code 127.0.0.1:0}) and a
 * virtual-thread executor.
 */
@Slf4j
public class JdkHttpMockServer implements AutoCloseable {

    private static final Set<String> HOP_BY_HOP_HEADERS = Set.of(
            "content-length",
            "transfer-encoding",
            "connection",
            "keep-alive");

    private final MockUpstream upstream;
    private final List<CompiledEndpoint> endpoints;
    private final MemoStore memoStore;
    private final MissPolicy missPolicy;
    private final boolean refreshStale;
    private final @Nullable MockResponseGenerator generator;
    private final InteractionRecorder recorder;
    private final JsonMapper jsonMapper;
    private final ConcurrentHashMap<String, CompletableFuture<MockHttpResponse>> inFlight = new ConcurrentHashMap<>();

    private @Nullable HttpServer server;
    private @Nullable ExecutorService executor;

    public JdkHttpMockServer(
            MockUpstream upstream,
            MemoStore memoStore,
            MissPolicy missPolicy,
            @Nullable MockResponseGenerator generator,
            InteractionRecorder recorder) {
        this(upstream, memoStore, missPolicy, false, generator, recorder, JsonMapper.shared());
    }

    public JdkHttpMockServer(
            MockUpstream upstream,
            MemoStore memoStore,
            MissPolicy missPolicy,
            boolean refreshStale,
            @Nullable MockResponseGenerator generator,
            InteractionRecorder recorder,
            JsonMapper jsonMapper) {
        this.upstream = Objects.requireNonNull(upstream, "upstream");
        this.memoStore = Objects.requireNonNull(memoStore, "memoStore");
        this.missPolicy = Objects.requireNonNull(missPolicy, "missPolicy");
        this.refreshStale = refreshStale;
        this.generator = generator;
        this.recorder = Objects.requireNonNull(recorder, "recorder");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");

        if (missPolicy == MissPolicy.GENERATE && generator == null) {
            throw new IllegalArgumentException(
                    "MockResponseGenerator is required when MissPolicy is GENERATE (upstream '"
                            + upstream.name() + "')");
        }

        this.endpoints = upstream.endpoints().stream()
                .map(ep -> new CompiledEndpoint(ep, PathTemplate.parse(ep.pathTemplate())))
                .sorted(Comparator.comparing(CompiledEndpoint::template))
                .toList();
    }

    /** Binds the server to {@code 127.0.0.1:0} and starts accepting requests. Idempotent. */
    public synchronized JdkHttpMockServer start() {
        if (server != null) {
            return this;
        }
        try {
            val httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            val vthreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
            httpServer.setExecutor(vthreadExecutor);
            httpServer.createContext("/", this::handleExchange);
            httpServer.start();
            this.server = httpServer;
            this.executor = vthreadExecutor;
            log.info("Started inquisitor-mock upstream '{}' at {}", upstream.name(), baseUrl());
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to start mock HTTP server for upstream '" + upstream.name() + "'", e);
        }
    }

    public MockUpstream upstream() {
        return upstream;
    }

    public synchronized int port() {
        if (server == null) {
            throw new IllegalStateException("Mock server for upstream '" + upstream.name() + "' is not started");
        }
        return server.getAddress().getPort();
    }

    public synchronized String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    @Override
    public synchronized void close() {
        val runningServer = this.server;
        val runningExecutor = this.executor;
        this.server = null;
        this.executor = null;

        if (runningServer != null) {
            runningServer.stop(0);
        }
        if (runningExecutor != null) {
            runningExecutor.close();
        }
    }

    private void handleExchange(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                val method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
                val uri = exchange.getRequestURI();
                val path = uri.getRawPath() == null || uri.getRawPath().isEmpty()
                        ? "/"
                        : decodePathPreservingSlashes(uri.getRawPath());
                val rawPathForMatch = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
                val queryParams = parseQuery(uri.getRawQuery());
                val headers = extractHeaders(exchange);
                val bodyBytes = exchange.getRequestBody().readAllBytes();
                val requestBody = bodyBytes.length == 0 ? null : new String(bodyBytes, StandardCharsets.UTF_8);

                val matched = findEndpoint(method, rawPathForMatch);
                if (matched == null) {
                    val diagnostic = diagnosticResponse(
                            501,
                            "Unmatched mock endpoint",
                            "No endpoint on mock upstream '" + upstream.name() + "' matched " + method + " " + path);
                    recordInteraction(
                            method, path, queryParams, headers, requestBody, diagnostic,
                            InteractionSource.UNMATCHED_ENDPOINT);
                    writeResponse(exchange, method, diagnostic);
                    return;
                }

                val mockRequest = new MockHttpRequest(
                        method,
                        path,
                        matched.pathVariables(),
                        queryParams,
                        headers,
                        requestBody);
                val endpoint = matched.endpoint();
                val schemaJson = ResponseSchemas.schemaFor(endpoint.responseType());
                val memoKey = MemoKey.from(upstream.name(), endpoint, mockRequest, schemaJson, jsonMapper);

                switch (memoStore.lookup(memoKey)) {
                    case MemoLookup.Hit hit -> {
                        recordInteraction(
                                method, path, queryParams, headers, requestBody, hit.response(),
                                InteractionSource.MEMO_HIT);
                        writeResponse(exchange, method, hit.response());
                    }
                    case MemoLookup.Stale stale -> handleStale(exchange, endpoint, mockRequest, memoKey, stale);
                    case MemoLookup.Miss miss -> handleMiss(exchange, endpoint, mockRequest, memoKey);
                }
            } catch (RuntimeException e) {
                log.error("Unexpected failure handling request on mock upstream '{}'", upstream.name(), e);
                if (exchange.getResponseCode() == -1) {
                    val fallback = diagnosticResponse(
                            500,
                            "Internal mock server error",
                            Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
                    writeResponse(exchange, exchange.getRequestMethod(), fallback);
                }
            }
        }
    }

    private void handleStale(
            HttpExchange exchange,
            MockEndpoint endpoint,
            MockHttpRequest request,
            MemoKey memoKey,
            MemoLookup.Stale stale) throws IOException {
        if (missPolicy == MissPolicy.GENERATE && refreshStale && generator != null) {
            generateAndRespond(exchange, endpoint, request, memoKey, true);
            return;
        }
        val diagnostic = diagnosticResponse(
                502,
                "Stale mock cassette",
                "Cassette entry at '" + stale.location() + "' for " + upstream.name()
                        + " (" + request.method() + " " + request.path() + ") has a stale contract fingerprint "
                        + "(recorded=" + stale.recordedFingerprint().substring(0, 12)
                        + ", current=" + stale.expectedFingerprint().substring(0, 12) + "). "
                        + "Refresh cassettes explicitly after changing an endpoint rule or response type.");
        recordInteraction(
                request.method(),
                request.path(),
                request.queryParams(),
                request.headers(),
                request.body(),
                diagnostic,
                InteractionSource.CACHE_MISS_REJECTED);
        writeResponse(exchange, request.method(), diagnostic);
    }

    private void handleMiss(
            HttpExchange exchange,
            MockEndpoint endpoint,
            MockHttpRequest request,
            MemoKey memoKey) throws IOException {
        if (missPolicy == MissPolicy.FAIL || generator == null) {
            val diagnostic = diagnosticResponse(
                    502,
                    "Mock replay cache miss",
                    "No recorded cassette matched " + request.method() + " " + request.path()
                            + " on upstream '" + upstream.name() + "' (hash="
                            + memoKey.requestHash().substring(0, 12) + ") in replay-only mode.");
            recordInteraction(
                    request.method(),
                    request.path(),
                    request.queryParams(),
                    request.headers(),
                    request.body(),
                    diagnostic,
                    InteractionSource.CACHE_MISS_REJECTED);
            writeResponse(exchange, request.method(), diagnostic);
            return;
        }
        generateAndRespond(exchange, endpoint, request, memoKey, false);
    }

    private void generateAndRespond(
            HttpExchange exchange,
            MockEndpoint endpoint,
            MockHttpRequest request,
            MemoKey memoKey,
            boolean overwrite) throws IOException {
        val created = new CompletableFuture<MockHttpResponse>();
        val existing = inFlight.putIfAbsent(memoKey.requestHash(), created);

        if (existing != null) {
            MockHttpResponse shared;
            try {
                shared = existing.join();
            } catch (CompletionException e) {
                val cause = e.getCause();
                writeGenerationFailure(
                        exchange,
                        request,
                        cause != null ? cause : e);
                return;
            }
            recordInteraction(
                    request.method(),
                    request.path(),
                    request.queryParams(),
                    request.headers(),
                    request.body(),
                    shared,
                    InteractionSource.MEMO_HIT);
            writeResponse(exchange, request.method(), shared);
            return;
        }

        try {
            if (memoStore.lookup(memoKey) instanceof MemoLookup.Hit hit) {
                created.complete(hit.response());
                recordInteraction(
                        request.method(),
                        request.path(),
                        request.queryParams(),
                        request.headers(),
                        request.body(),
                        hit.response(),
                        InteractionSource.MEMO_HIT);
                writeResponse(exchange, request.method(), hit.response());
                return;
            }

            MockHttpResponse generated;
            try {
                generated = Objects.requireNonNull(generator).generate(upstream.name(), endpoint, request);
            } catch (RuntimeException e) {
                created.completeExceptionally(e);
                writeGenerationFailure(exchange, request, e);
                return;
            }

            memoStore.put(memoKey, generated, overwrite);
            created.complete(generated);
            recordInteraction(
                    request.method(),
                    request.path(),
                    request.queryParams(),
                    request.headers(),
                    request.body(),
                    generated,
                    InteractionSource.GENERATED);
            writeResponse(exchange, request.method(), generated);
        } catch (RuntimeException | Error t) {
            if (!created.isDone()) {
                created.completeExceptionally(t);
            }
            throw t;
        } finally {
            inFlight.remove(memoKey.requestHash(), created);
        }
    }

    private void writeGenerationFailure(
            HttpExchange exchange,
            MockHttpRequest request,
            Throwable error) throws IOException {
        log.warn("Mock LLM generation failed for upstream '{}' ({} {}): {}",
                upstream.name(), request.method(), request.path(), error.getMessage());
        val diagnostic = diagnosticResponse(
                502,
                "Mock LLM generation failed",
                Objects.toString(error.getMessage(), error.getClass().getSimpleName()));
        recordInteraction(
                request.method(),
                request.path(),
                request.queryParams(),
                request.headers(),
                request.body(),
                diagnostic,
                InteractionSource.GENERATION_FAILED);
        writeResponse(exchange, request.method(), diagnostic);
    }

    private void recordInteraction(
            String method,
            String path,
            Map<String, List<String>> queryParams,
            Map<String, List<String>> headers,
            @Nullable String requestBody,
            MockHttpResponse response,
            InteractionSource source) {
        recorder.record(new RecordedInteraction(
                upstream.name(),
                method,
                path,
                queryParams,
                headers,
                requestBody,
                response.status(),
                response.body(),
                source,
                Instant.now()));
    }

    private void writeResponse(HttpExchange exchange, String requestMethod, MockHttpResponse response)
            throws IOException {
        val responseHeaders = exchange.getResponseHeaders();
        boolean hasContentType = false;
        for (val entry : response.headers().entrySet()) {
            val lower = entry.getKey().toLowerCase(Locale.ROOT);
            if (HOP_BY_HOP_HEADERS.contains(lower)) {
                continue;
            }
            if ("content-type".equals(lower)) {
                hasContentType = true;
            }
            responseHeaders.set(entry.getKey(), entry.getValue());
        }

        val status = response.status();
        val omitBody = "HEAD".equalsIgnoreCase(requestMethod)
                || status == 204
                || status == 304
                || response.body() == null;

        if (omitBody) {
            // In jdk.httpserver, responseLength == -1 means empty body (0 means chunked!).
            exchange.sendResponseHeaders(status, -1);
            return;
        }

        if (!hasContentType) {
            responseHeaders.set("Content-Type", "application/json");
        }

        val bodyNode = Objects.requireNonNull(response.body());
        val contentType = responseHeaders.getFirst("Content-Type");
        byte[] payload = contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith("text/")
                && bodyNode.isString()
                ? bodyNode.asString().getBytes(StandardCharsets.UTF_8)
                : jsonMapper.writeValueAsBytes(bodyNode);

        if (payload.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, payload.length);
        try (val out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    private MockHttpResponse diagnosticResponse(int status, String error, String detail) {
        val obj = jsonMapper.createObjectNode();
        obj.put("error", error);
        obj.put("upstream", upstream.name());
        obj.put("detail", detail);
        obj.put("status", status);
        return MockHttpResponse.json(status, (JsonNode) obj);
    }

    private @Nullable MatchedEndpoint findEndpoint(String method, String rawPath) {
        for (val candidate : endpoints) {
            if (!candidate.endpoint().method().equals(method)) {
                continue;
            }
            val matchedVars = candidate.template().match(rawPath);
            if (matchedVars.isPresent()) {
                return new MatchedEndpoint(candidate.endpoint(), matchedVars.get());
            }
        }
        return null;
    }

    private static String decodePathPreservingSlashes(String rawPath) {
        val segments = rawPath.split("/", -1);
        val sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            // Preserve '+' literally and keep '%2F'/'%2f' encoded so segment boundaries
            // are never collapsed (e.g. '/objects/a%2Fb/c' vs '/objects/a/b%2Fc').
            val safeSegment = segments[i]
                    .replace("+", "%2B")
                    .replaceAll("(?i)%2f", "%252F");
            sb.append(URLDecoder.decode(safeSegment, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static Map<String, List<String>> parseQuery(@Nullable String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Map.of();
        }
        val params = new LinkedHashMap<String, List<String>>();
        for (val pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            val eq = pair.indexOf('=');
            val rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            val rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
            val key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            val value = URLDecoder.decode(rawVal, StandardCharsets.UTF_8);
            params.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        return params;
    }

    private static Map<String, List<String>> extractHeaders(HttpExchange exchange) {
        val map = new LinkedHashMap<String, List<String>>();
        exchange.getRequestHeaders().forEach((name, values) -> map.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
        return map;
    }

    private record CompiledEndpoint(MockEndpoint endpoint, PathTemplate template) {
    }

    private record MatchedEndpoint(MockEndpoint endpoint, Map<String, String> pathVariables) {
    }
}
