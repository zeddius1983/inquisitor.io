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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.inquisitor.harness.logging.HttpRequestLogger;
import lombok.val;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class HttpRequestToolTest {

    private static HttpServer server;
    private static HttpRequestTool tool;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ping", exchange -> respond(exchange, 200, "{\"msg\":\"pong\"}"));
        server.createContext("/missing", exchange -> respond(exchange, 404, "{\"error\":\"not found\"}"));
        server.createContext("/echo", exchange -> {
            val received = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            respond(exchange, 201, received);
        });
        server.createContext("/query", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "query=[" + exchange.getRequestURI().getQuery() + "]");
        });
        server.createContext("/headers", exchange -> {
            val requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
            val contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "X-Request-Id=" + requestId + " Content-Type=" + contentType);
        });
        server.start();

        val registry = new HttpTargetRegistry();
        registry.register("app", HttpTarget.of("http://127.0.0.1:" + server.getAddress().getPort()));
        tool = new HttpRequestTool(registry);
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @Test
    void returnsStatusAndBodyForSuccess() {
        val response = tool.httpRequest(null, "GET", "/ping", null, null);

        assertThat(response).contains("HTTP 200").contains("\"msg\":\"pong\"");
    }

    @Test
    void capturesErrorStatusInsteadOfThrowing() {
        val response = tool.httpRequest(null, "GET", "/missing", null, null);

        assertThat(response).contains("HTTP 404").contains("not found");
    }

    @Test
    void sendsRequestBody() {
        val response = tool.httpRequest(null, "POST", "/echo", "{\"a\":1}", null);

        assertThat(response).contains("HTTP 201").contains("\"a\":1");
    }

    @Test
    void sendsCustomHeadersAndContentType() {
        val response = tool.httpRequest(null, "POST", "/headers", "plain text body",
                "X-Request-Id: req-001\nContent-Type: text/plain");

        assertThat(response).contains("HTTP 200")
                .contains("X-Request-Id=req-001")
                .contains("Content-Type=text/plain");
    }

    @Test
    void defaultsToJsonContentTypeWhenBodyHasNoContentTypeHeader() {
        val response = tool.httpRequest(null, "POST", "/headers", "{\"a\":1}", "X-Request-Id: req-002");

        assertThat(response).contains("HTTP 200")
                .contains("X-Request-Id=req-002")
                .contains("Content-Type=application/json");
    }

    @Test
    void reportsResolvedTargetAndEffectiveRequestAndResponseData() {
        val registry = new HttpTargetRegistry();
        registry.register("app", HttpTarget.of(
                "http://localhost:" + server.getAddress().getPort()));
        val logger = mock(HttpRequestLogger.class);
        val loggedTool = new HttpRequestTool(registry, logger);

        loggedTool.httpRequest(null, "post", "/echo", "{\"a\":1}", null);

        val request = ArgumentCaptor.forClass(HttpRequestLogger.Request.class);
        verify(logger).requestStarted(request.capture());
        assertThat(request.getValue().target()).isEqualTo("localhost");
        assertThat(request.getValue().method()).isEqualTo("POST");
        assertThat(request.getValue().headers())
                .containsEntry("Content-Type", "application/json");

        val response = ArgumentCaptor.forClass(HttpRequestLogger.Response.class);
        verify(logger).requestCompleted(request.capture(), response.capture());
        assertThat(response.getValue().status()).isEqualTo(201);
        assertThat(response.getValue().contentType()).isEqualTo("application/json");
        assertThat(response.getValue().body()).isEqualTo("{\"a\":1}");
    }

    @Test
    void rejectsUnknownTargetAsAToolError() {
        val response = tool.httpRequest("nope", "GET", "/ping", null, null);

        assertThat(response)
                .startsWith("Tool error: Unknown HTTP target 'nope'")
                .contains("The request was not sent.")
                .contains("target set to one of [app]");
    }

    @Test
    void rejectsAMissingMethodWithoutSendingAnything() {
        val logger = mock(HttpRequestLogger.class);
        val loggingTool = new HttpRequestTool(registry(), logger);

        // Spring AI passes null for an argument the model left out.
        val response = loggingTool.httpRequest(null, null, "/ping", null, null);

        assertThat(response).isEqualTo("Tool error: the method argument is missing. The request was not sent. "
                + "Call httpRequest again with method set to one of GET, POST, PUT, PATCH, DELETE.");
        verify(logger, never()).requestStarted(any());
        val logged = ArgumentCaptor.forClass(HttpRequestLogger.Request.class);
        verify(logger).requestFailed(logged.capture(), eq(response));
        assertThat(logged.getValue().method()).isEqualTo("?");
        assertThat(logged.getValue().path()).isEqualTo("/ping");
    }

    @Test
    void rejectsABlankMethod() {
        assertThat(tool.httpRequest(null, "  ", "/ping", null, null))
                .startsWith("Tool error: the method argument is missing.");
    }

    @Test
    void rejectsAnUnsupportedMethodInsteadOfSendingIt() {
        val logger = mock(HttpRequestLogger.class);
        val loggingTool = new HttpRequestTool(registry(), logger);

        val response = loggingTool.httpRequest(null, "FETCH", "/ping", null, null);

        assertThat(response).startsWith("Tool error: the method 'FETCH' is not supported. The request was not sent.")
                .endsWith("one of GET, POST, PUT, PATCH, DELETE.");
        verify(logger, never()).requestStarted(any());
    }

    @Test
    void acceptsAMethodInAnyCase() {
        assertThat(tool.httpRequest(null, " get ", "/ping", null, null)).contains("HTTP 200");
    }

    @Test
    void rejectsAMissingPath() {
        assertThat(tool.httpRequest(null, "GET", null, null, null))
                .startsWith("Tool error: the path argument is missing. The request was not sent.")
                .contains("e.g. /accounts/42");
    }

    @Test
    void keepsTrailingWhitespaceThatBelongsToAQueryValue() {
        // The trailing space belongs to the owner value and must reach the application.
        assertThat(tool.httpRequest(null, "GET", " /query?owner=Jackie ", null, null))
                .contains("HTTP 200")
                .contains("query=[owner=Jackie ]");
    }

    @Test
    void rejectsAPathWithoutALeadingSlash() {
        assertThat(tool.httpRequest(null, "GET", "ping", null, null))
                .startsWith("Tool error: the path 'ping' does not start with /. The request was not sent.");
    }

    @Test
    void returnsAnUnexpectedFailureAsAToolError() {
        val logger = mock(HttpRequestLogger.class);
        val loggingTool = new HttpRequestTool(registry(), logger);

        // An unparseable Content-Type fails inside the tool, not at the application.
        val response = loggingTool.httpRequest(null, "POST", "/echo", "{}", "Content-Type: not a type");

        assertThat(response).startsWith("Tool error: httpRequest failed unexpectedly: InvalidMediaTypeException")
                .endsWith("Check the arguments and call it again.");
        val started = ArgumentCaptor.forClass(HttpRequestLogger.Request.class);
        val failed = ArgumentCaptor.forClass(HttpRequestLogger.Request.class);
        verify(logger).requestStarted(started.capture());
        verify(logger).requestFailed(failed.capture(), eq(response));
        assertThat(failed.getValue()).isEqualTo(started.getValue());
        assertThat(failed.getValue().target()).isEqualTo("127.0.0.1");
    }

    private static HttpTargetRegistry registry() {
        val registry = new HttpTargetRegistry();
        registry.register("app", HttpTarget.of("http://127.0.0.1:" + server.getAddress().getPort()));
        return registry;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        val bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (val out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
