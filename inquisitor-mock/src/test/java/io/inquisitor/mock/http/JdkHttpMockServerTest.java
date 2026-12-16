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

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import io.inquisitor.mock.InteractionRecorder;
import io.inquisitor.mock.InteractionSource;
import io.inquisitor.mock.MockHttpResponse;
import io.inquisitor.mock.MockUpstream;
import io.inquisitor.mock.RecordedInteraction;
import io.inquisitor.mock.llm.MockResponseGenerator;
import io.inquisitor.mock.memo.FileCassetteMemoStore;
import io.inquisitor.mock.memo.InMemoryMemoStore;
import io.inquisitor.mock.memo.MissPolicy;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class JdkHttpMockServerTest {

    record FxRateResponse(String base, String quote, BigDecimal rate) {
    }

    record ComplianceReceipt(String receiptId, String status) {
    }

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.shared();

    @Test
    void liveGenerationMemoizesInSessionRedactsSensitiveHeadersAndPrioritizesLiteralRoutes()
            throws Exception {
        val upstream = MockUpstream.http("fx")
                .bindUrlTo("demo.fx.base-url")
                .get("/rates/{base}/{quote}", FxRateResponse.class, "Return spot FX rate")
                .get("/rates/health", "Return status UP")
                .build();

        val llmCalls = new AtomicInteger();
        MockResponseGenerator generator = (upstreamName, endpoint, request) -> {
            llmCalls.incrementAndGet();
            if ("/rates/health".equals(endpoint.pathTemplate())) {
                return MockHttpResponse.json(200, mapper.readTree("{\"status\":\"UP\"}"));
            }
            val quote = request.pathVariables().get("quote");
            if ("ZZZ".equals(quote)) {
                return MockHttpResponse.json(404, mapper.readTree("{\"error\":\"Unknown currency\"}"));
            }
            return MockHttpResponse.of(
                    200,
                    Map.of("X-Mock-Test", "fx"),
                    mapper.readTree("{\"base\":\"" + request.pathVariables().get("base")
                            + "\",\"quote\":\"" + quote + "\",\"rate\":0.92}"));
        };

        val recorder = new InteractionRecorder();
        try (val server = new JdkHttpMockServer(
                upstream,
                new InMemoryMemoStore(),
                MissPolicy.GENERATE,
                generator,
                recorder).start()) {

            // First call -> GENERATED
            val first = httpClient.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/rates/USD/EUR"))
                            .header("Authorization", "Bearer top-secret")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(first.statusCode()).isEqualTo(200);
            assertThat(first.headers().firstValue("X-Mock-Test")).contains("fx");
            assertThat(mapper.readTree(first.body()).get("rate").decimalValue())
                    .isEqualByComparingTo("0.92");

            // Second identical call -> MEMO_HIT (generator not invoked again)
            val second = httpClient.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/rates/USD/EUR"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(second.statusCode()).isEqualTo(200);
            assertThat(llmCalls.get()).isEqualTo(1);

            // Non-2xx response on typed endpoint
            val notFound = httpClient.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/rates/USD/ZZZ"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(notFound.statusCode()).isEqualTo(404);

            // Unmatched endpoint -> 501 diagnostic
            val unmatched = httpClient.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/unknown"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(unmatched.statusCode()).isEqualTo(501);

            // Spy ledger verification
            val recorded = recorder.interactions();
            assertThat(recorded).hasSize(4);
            assertThat(recorded.get(0).source()).isEqualTo(InteractionSource.GENERATED);
            assertThat(recorded.get(0).headers().get("authorization"))
                    .containsExactly(RecordedInteraction.REDACTED);
            assertThat(recorded.get(1).source()).isEqualTo(InteractionSource.MEMO_HIT);
            assertThat(recorded.get(3).source()).isEqualTo(InteractionSource.UNMATCHED_ENDPOINT);
        }
    }

    @Test
    void recordsCassetteThenReplaysOfflineWithoutAnyGeneratorAndFlagsMissOrStaleContract(
            @TempDir Path cassetteDir) throws Exception {
        val complianceUpstream = MockUpstream.http("compliance")
                .bindUrlTo("demo.compliance.base-url")
                .post("/reports/large-transfer", ComplianceReceipt.class,
                        "Accept transfer >= 10000 and return 201 ACCEPTED")
                .build();

        val store = new FileCassetteMemoStore(cassetteDir);

        // 1. Record cassette on random port #1
        try (val recordingServer = new JdkHttpMockServer(
                complianceUpstream,
                store,
                MissPolicy.GENERATE,
                (upstreamName, endpoint, request) -> MockHttpResponse.json(
                        201,
                        mapper.readTree("{\"receiptId\":\"rcpt-101\",\"status\":\"ACCEPTED\"}")),
                new InteractionRecorder()).start()) {

            val res = httpClient.send(
                    HttpRequest.newBuilder(URI.create(recordingServer.baseUrl() + "/reports/large-transfer"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"transferId\":\"tx-1\",\"amount\":15000}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(201);
        }

        // 2. Replay offline on random port #2 with generator == null and reordered JSON keys!
        val replayRecorder = new InteractionRecorder();
        try (val replayServer = new JdkHttpMockServer(
                complianceUpstream,
                store,
                MissPolicy.FAIL,
                null,
                replayRecorder).start()) {

            val hit = httpClient.send(
                    HttpRequest.newBuilder(URI.create(replayServer.baseUrl() + "/reports/large-transfer"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"amount\": 15000, \"transferId\": \"tx-1\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(hit.statusCode()).isEqualTo(201);
            assertThat(mapper.readTree(hit.body()).get("receiptId").asString()).isEqualTo("rcpt-101");

            val miss = httpClient.send(
                    HttpRequest.newBuilder(URI.create(replayServer.baseUrl() + "/reports/large-transfer"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"transferId\":\"tx-999\",\"amount\":25000}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(miss.statusCode()).isEqualTo(502);
            assertThat(miss.body()).contains("Mock replay cache miss");

            assertThat(replayRecorder.interactions()).extracting(RecordedInteraction::source)
                    .containsExactly(InteractionSource.MEMO_HIT, InteractionSource.CACHE_MISS_REJECTED);
        }

        // 3. Replay with modified rule -> 502 Stale mock cassette
        val changedRuleUpstream = MockUpstream.http("compliance")
                .post("/reports/large-transfer", ComplianceReceipt.class,
                        "CHANGED RULE: require manual review for >= 10000")
                .build();
        try (val staleServer = new JdkHttpMockServer(
                changedRuleUpstream,
                store,
                MissPolicy.FAIL,
                null,
                new InteractionRecorder()).start()) {

            val stale = httpClient.send(
                    HttpRequest.newBuilder(URI.create(staleServer.baseUrl() + "/reports/large-transfer"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"transferId\":\"tx-1\",\"amount\":15000}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(stale.statusCode()).isEqualTo(502);
            assertThat(stale.body()).contains("Stale mock cassette");
        }
    }
}
