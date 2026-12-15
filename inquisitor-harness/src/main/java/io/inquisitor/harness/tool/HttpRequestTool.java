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

package io.inquisitor.harness.tool;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.inquisitor.harness.logging.HttpRequestLogger;
import io.inquisitor.harness.logging.plain.PlainHttpRequestLogger;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Tool that lets the LLM make HTTP requests against a registered {@link HttpTarget}.
 *
 * <p>Error status codes (4xx/5xx) are returned to the model as data, not thrown —
 * a 404 or 422 is often the expected outcome of a step. Connection failures are
 * returned as a readable error string.
 *
 * <p>Arguments are checked before anything is sent: a missing or unsupported
 * {@code method}, a missing {@code path} or one without a leading {@code /}, and an
 * unknown {@code target} are returned as a {@linkplain ToolErrors tool error} that says
 * how to call again, so the model can correct the call within the step.
 */
public class HttpRequestTool {

    /** The methods the tool sends; anything else is rejected as a tool error. */
    private static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final String METHODS_TEXT = String.join(", ", METHODS);

    private final HttpTargetRegistry registry;
    private final HttpRequestLogger logger;

    public HttpRequestTool(HttpTargetRegistry registry) {
        this(registry, new PlainHttpRequestLogger());
    }

    public HttpRequestTool(HttpTargetRegistry registry, HttpRequestLogger logger) {
        this.registry = registry;
        this.logger = logger;
    }

    @Tool(description = "Make an HTTP request to a target application and return its response "
            + "(status code, content type and body). Use this to drive and inspect the application under test.")
    public String httpRequest(
            @ToolParam(required = false,
                    description = "target name; omit when there is only one target (the application under test)")
            @Nullable String target,
            @ToolParam(description = "HTTP method: GET, POST, PUT, PATCH or DELETE") String method,
            @ToolParam(description = "request path with optional query string, written raw and "
                    + "unencoded — the tool URL-encodes it. E.g. /accounts/42 or /accounts?owner=Jackie C. "
                    + "Never percent-encode values yourself (no %20): it would be encoded twice.")
            String path,
            @ToolParam(required = false, description = "request body, or empty for none")
            @Nullable String body,
            @ToolParam(required = false,
                    description = "extra request headers, one per line as \"Name: Value\", e.g. "
                            + "\"X-Request-Id: req-001\". Add a \"Content-Type: ...\" line for a non-JSON "
                            + "body; when a body is sent without one, application/json is assumed.")
            @Nullable String headers) {

        // Spring AI binds an argument the model left out as null, whatever the schema
        // says, so the arguments are checked before anything is sent.
        val rejection = validate(target, method, path);
        if (rejection != null) {
            logger.requestFailed(rejectedRequest(target, method, path, body), rejection);
            return rejection;
        }
        try {
            // Only leading whitespace is dropped: a path never starts with a space, but a
            // trailing one can belong to a raw query value (?owner=Jackie ).
            return send(target, method.strip().toUpperCase(Locale.ROOT), path.stripLeading(), body, headers);
        } catch (RuntimeException e) {
            // A failure the checks above didn't foresee (e.g. a malformed Content-Type):
            // still a result the model can read and act on, not an exception.
            val error = ToolErrors.unexpected("httpRequest", e);
            logger.requestFailed(rejectedRequest(target, method, path, body), error);
            return error;
        }
    }

    /** A tool error for arguments the request can't be sent with, or null when they're valid. */
    private @Nullable String validate(@Nullable String target, @Nullable String method, @Nullable String path) {
        val notSent = "The request was not sent.";
        if (ToolErrors.isMissing(method)) {
            return ToolErrors.rejected("the method argument is missing", notSent,
                    "Call httpRequest again with method set to one of " + METHODS_TEXT + ".");
        }
        val normalizedMethod = method.strip().toUpperCase(Locale.ROOT);
        if (!METHODS.contains(normalizedMethod)) {
            return ToolErrors.rejected("the method '" + method.strip() + "' is not supported", notSent,
                    "Call httpRequest again with method set to one of " + METHODS_TEXT + ".");
        }
        if (ToolErrors.isMissing(path)) {
            return ToolErrors.rejected("the path argument is missing", notSent,
                    "Call httpRequest again with path set to the request path, e.g. /accounts/42.");
        }
        if (!path.stripLeading().startsWith("/")) {
            return ToolErrors.rejected("the path '" + path.strip() + "' does not start with /", notSent,
                    "Call httpRequest again with a path that starts with /, e.g. /accounts/42.");
        }
        try {
            registry.resolve(target);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ToolErrors.rejected(
                    ToolErrors.withoutPeriod(e.getMessage(), "the target could not be resolved"), notSent,
                    "Call httpRequest again with target set to one of " + registry.names()
                            + ", or omit it when there is only one.");
        }
        return null;
    }

    /** What is logged for a call that was rejected or failed: the arguments as the model sent them. */
    private static HttpRequestLogger.Request rejectedRequest(
            @Nullable String target, @Nullable String method, @Nullable String path, @Nullable String body) {
        return new HttpRequestLogger.Request(
                ToolErrors.isMissing(target) ? "?" : target.strip(),
                ToolErrors.isMissing(method) ? "?" : method.strip(),
                ToolErrors.isMissing(path) ? "?" : path.stripLeading(),
                Map.of(),
                body);
    }

    private String send(
            @Nullable String target, String normalizedMethod, String path,
            @Nullable String body, @Nullable String headers) {

        val httpTarget = registry.resolve(target);
        val targetName = resolvedTargetName(target);
        val targetHost = targetHost(httpTarget, targetName);
        val httpMethod = HttpMethod.valueOf(normalizedMethod);
        val client = RestClient.builder().baseUrl(httpTarget.baseUrl()).build();

        // Per-target default headers first, then the per-request ones (which win on conflict).
        val merged = new LinkedHashMap<String, String>(httpTarget.defaultHeaders());
        parseHeaders(headers, merged);

        // Content-Type is applied alongside the body (case-insensitive lookup); every other
        // header is set directly on the request.
        String contentType = null;
        for (val header : merged.entrySet()) {
            if (header.getKey().equalsIgnoreCase(HttpHeaders.CONTENT_TYPE)) {
                contentType = header.getValue();
            }
        }
        val hasBody = body != null && !body.isBlank();
        val effectiveHeaders = new LinkedHashMap<>(merged);
        if (hasBody && (contentType == null || contentType.isBlank())) {
            effectiveHeaders.put(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        val request = new HttpRequestLogger.Request(
                targetHost, normalizedMethod, path, effectiveHeaders, body);
        logger.requestStarted(request);

        try {
            val spec = client.method(httpMethod).uri(path);
            for (val header : merged.entrySet()) {
                if (!header.getKey().equalsIgnoreCase(HttpHeaders.CONTENT_TYPE)) {
                    spec.header(header.getKey(), header.getValue());
                }
            }

            if (hasBody) {
                val mediaType = contentType != null && !contentType.isBlank()
                        ? MediaType.parseMediaType(contentType)
                        : MediaType.APPLICATION_JSON;
                spec.contentType(mediaType).body(body);
            } else if (contentType != null && !contentType.isBlank()) {
                spec.header(HttpHeaders.CONTENT_TYPE, contentType);
            }

            val response = spec.retrieve()
                    .onStatus(status -> true, (clientRequest, ignored) -> { })
                    .toEntity(String.class);
            val result = formatResponse(response.getStatusCode(), response.getHeaders(), response.getBody());
            val responseContentType = response.getHeaders().getContentType();
            logger.requestCompleted(request, new HttpRequestLogger.Response(
                    response.getStatusCode().value(),
                    responseContentType == null ? null : responseContentType.toString(),
                    response.getBody()));
            return result;
        } catch (RestClientException e) {
            val error = "HTTP request failed: " + e.getMessage();
            logger.requestFailed(request, error);
            return error;
        } catch (RuntimeException e) {
            val error = ToolErrors.unexpected("httpRequest", e);
            logger.requestFailed(request, error);
            return error;
        }
    }

    private String resolvedTargetName(@Nullable String target) {
        return target == null || target.isBlank()
                ? registry.names().iterator().next()
                : target.strip();
    }

    private static String targetHost(HttpTarget target, String fallback) {
        try {
            val host = URI.create(target.baseUrl()).getHost();
            return host == null || host.isBlank() ? fallback : host;
        }
        catch (IllegalArgumentException exception) {
            return fallback;
        }
    }

    /** Parses {@code "Name: Value"} lines into {@code target}; blanks are ignored, later lines win. */
    private static void parseHeaders(@Nullable String headers, Map<String, String> target) {
        if (headers == null || headers.isBlank()) {
            return;
        }
        for (val line : headers.lines().toList()) {
            val trimmed = line.strip();
            val colon = trimmed.indexOf(':');
            if (colon > 0) {
                target.put(trimmed.substring(0, colon).strip(), trimmed.substring(colon + 1).strip());
            }
        }
    }

    private static String formatResponse(HttpStatusCode status, HttpHeaders headers, @Nullable String body) {
        return "HTTP %d%nContent-Type: %s%n%n%s".formatted(
                status.value(),
                headers.getContentType(),
                body == null ? "" : body);
    }
}
