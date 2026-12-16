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

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.inquisitor.mock.MockEndpoint;
import io.inquisitor.mock.MockHttpRequest;
import io.inquisitor.mock.MockHttpResponse;
import io.inquisitor.mock.llm.ResponseSchemas;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

class MemoStoreTest {

    record FxRate(String base, String quote, BigDecimal rate) {
    }

    record FxRateV2(String base, String quote, BigDecimal rate, String provider) {
    }

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    @Test
    void canonicalKeyIgnoresQueryKeyOrderJsonFieldOrderAndUnoptedHeaders() {
        val endpoint = MockEndpoint.builder("POST", "/quotes")
                .responseType(FxRate.class)
                .rule("Return quote")
                .build();
        val schema = ResponseSchemas.schemaFor(endpoint.responseType());

        val query1 = new LinkedHashMap<String, List<String>>();
        query1.put("b", List.of("2"));
        query1.put("a", List.of("1"));

        val query2 = new LinkedHashMap<String, List<String>>();
        query2.put("a", List.of("1"));
        query2.put("b", List.of("2"));

        val req1 = new MockHttpRequest(
                "POST",
                "/quotes/",
                Map.of(),
                query1,
                Map.of("host", List.of("127.0.0.1:51111"), "user-agent", List.of("client-a")),
                "{\"quote\":\"EUR\",\"base\":\"USD\"}");
        val req2 = new MockHttpRequest(
                "POST",
                "/quotes",
                Map.of(),
                query2,
                Map.of("host", List.of("127.0.0.1:62222"), "user-agent", List.of("client-b")),
                "{ \"base\": \"USD\", \"quote\": \"EUR\" }");

        val key1 = MemoKey.from("fx", endpoint, req1, schema, mapper);
        val key2 = MemoKey.from("fx", endpoint, req2, schema, mapper);

        assertThat(key1.requestHash()).isEqualTo(key2.requestHash());
        assertThat(key1.contractFingerprint()).isEqualTo(key2.contractFingerprint());
    }

    @Test
    void distinguishesCommaContainingSingleValueFromMultiValueQueryAndHeaders() {
        val endpoint = MockEndpoint.builder("GET", "/search")
                .rule("Search items")
                .matchHeaders("X-Tag")
                .build();

        val singleQueryVal = new MockHttpRequest(
                "GET", "/search", Map.of(), Map.of("q", List.of("a, b")), Map.of(), null);
        val multiQueryVal = new MockHttpRequest(
                "GET", "/search", Map.of(), Map.of("q", List.of("a", "b")), Map.of(), null);

        assertThat(MemoKey.from("catalog", endpoint, singleQueryVal, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("catalog", endpoint, multiQueryVal, null, mapper).requestHash());

        val singleHeaderVal = new MockHttpRequest(
                "GET", "/search", Map.of(), Map.of(), Map.of("x-tag", List.of("a, b")), null);
        val multiHeaderVal = new MockHttpRequest(
                "GET", "/search", Map.of(), Map.of(), Map.of("x-tag", List.of("a", "b")), null);

        assertThat(MemoKey.from("catalog", endpoint, singleHeaderVal, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("catalog", endpoint, multiHeaderVal, null, mapper).requestHash());
    }

    @Test
    void preservesPathVariableBoundariesAndNonJsonBodyWhitespace() {
        val objectEndpoint = MockEndpoint.builder("POST", "/objects/{bucket}/{key}")
                .rule("Store text payload")
                .build();

        // Even if decoded paths looked alike, distinct pathVariables must produce distinct hashes.
        val bucketSlash = new MockHttpRequest(
                "POST", "/objects/a/b/c", Map.of("bucket", "a/b", "key", "c"), Map.of(), Map.of(), "hello");
        val keySlash = new MockHttpRequest(
                "POST", "/objects/a/b/c", Map.of("bucket", "a", "key", "b/c"), Map.of(), Map.of(), "hello");

        assertThat(MemoKey.from("s3", objectEndpoint, bucketSlash, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("s3", objectEndpoint, keySlash, null, mapper).requestHash());

        // Non-JSON plain-text bodies must preserve leading/trailing whitespace and whitespace-only bodies.
        val trimmedText = new MockHttpRequest(
                "POST", "/objects/b/k", Map.of("bucket", "b", "key", "k"), Map.of(), Map.of(), "hello");
        val paddedText = new MockHttpRequest(
                "POST", "/objects/b/k", Map.of("bucket", "b", "key", "k"), Map.of(), Map.of(), " hello ");
        val spacesOnly = new MockHttpRequest(
                "POST", "/objects/b/k", Map.of("bucket", "b", "key", "k"), Map.of(), Map.of(), "   ");
        val absentBody = new MockHttpRequest(
                "POST", "/objects/b/k", Map.of("bucket", "b", "key", "k"), Map.of(), Map.of(), null);

        val hashes = List.of(
                MemoKey.from("s3", objectEndpoint, trimmedText, null, mapper).requestHash(),
                MemoKey.from("s3", objectEndpoint, paddedText, null, mapper).requestHash(),
                MemoKey.from("s3", objectEndpoint, spacesOnly, null, mapper).requestHash(),
                MemoKey.from("s3", objectEndpoint, absentBody, null, mapper).requestHash());
        assertThat(hashes).doesNotHaveDuplicates();
    }

    @Test
    void preservesHighPrecisionDecimalsAndBigIntegersWhenCanonicalizingJsonBodies() {
        val endpoint = MockEndpoint.builder("POST", "/ledger")
                .rule("Record high-precision entry")
                .build();

        val dec1 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"amount\": 9007199254740992.0}");
        val dec2 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"amount\": 9007199254740993.0}");
        assertThat(MemoKey.from("ledger", endpoint, dec1, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("ledger", endpoint, dec2, null, mapper).requestHash());

        val scale1 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"amount\": 10.0}");
        val scale2 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"amount\": 10.00}");
        assertThat(MemoKey.from("ledger", endpoint, scale1, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("ledger", endpoint, scale2, null, mapper).requestHash());

        val bigInt1 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"id\": 9223372036854775808}");
        val bigInt2 = new MockHttpRequest(
                "POST", "/ledger", Map.of(), Map.of(), Map.of(), "{\"id\": 9223372036854775809}");
        assertThat(MemoKey.from("ledger", endpoint, bigInt1, null, mapper).requestHash())
                .isNotEqualTo(MemoKey.from("ledger", endpoint, bigInt2, null, mapper).requestHash());
    }

    @Test
    void optedInSensitiveMatchHeaderDistinguishesRequestsWithoutPersistingRawSecret(@TempDir Path tempDir)
            throws Exception {
        val endpoint = MockEndpoint.builder("GET", "/me")
                .rule("Return caller profile")
                .matchHeaders("Authorization", "X-Tenant")
                .build();

        val reqA = new MockHttpRequest(
                "GET",
                "/me",
                Map.of(),
                Map.of(),
                Map.of("authorization", List.of("Bearer super-secret-token-A"), "x-tenant", List.of("acme")),
                null);
        val reqB = new MockHttpRequest(
                "GET",
                "/me",
                Map.of(),
                Map.of(),
                Map.of("authorization", List.of("Bearer super-secret-token-B"), "x-tenant", List.of("acme")),
                null);

        val keyA = MemoKey.from("auth", endpoint, reqA, null, mapper);
        val keyB = MemoKey.from("auth", endpoint, reqB, null, mapper);

        assertThat(keyA.requestHash()).isNotEqualTo(keyB.requestHash());

        val store = new FileCassetteMemoStore(tempDir);
        store.put(keyA, MockHttpResponse.json(200, mapper.readTree("{\"user\":\"alice\"}")), false);

        val rawCassette = Files.readString(store.cassettePath(keyA));
        assertThat(rawCassette).doesNotContain("super-secret-token-A");
        assertThat(rawCassette).contains("sha256:");
    }

    @Test
    void fileCassetteStoreRoundTripsPreservesExistingAndDetectsStaleContract(@TempDir Path tempDir)
            throws Exception {
        val store = new FileCassetteMemoStore(tempDir);
        val endpointV1 = MockEndpoint.builder("GET", "/rates/{base}/{quote}")
                .responseType(FxRate.class)
                .rule("Return USD/EUR 0.92")
                .build();
        val req = new MockHttpRequest(
                "GET",
                "/rates/USD/EUR",
                Map.of("base", "USD", "quote", "EUR"),
                Map.of(),
                Map.of(),
                null);
        val keyV1 = MemoKey.from("fx", endpointV1, req, ResponseSchemas.schemaFor(FxRate.class), mapper);

        assertThat(store.lookup(keyV1)).isEqualTo(new MemoLookup.Miss());

        val firstResponse = MockHttpResponse.json(
                200,
                mapper.readTree("{\"base\":\"USD\",\"quote\":\"EUR\",\"rate\":0.92}"));
        store.put(keyV1, firstResponse, false);

        // overwrite=false preserves the committed cassette
        val replacement = MockHttpResponse.json(
                200,
                mapper.readTree("{\"base\":\"USD\",\"quote\":\"EUR\",\"rate\":0.99}"));
        store.put(keyV1, replacement, false);

        assertThat(store.lookup(keyV1)).isEqualTo(new MemoLookup.Hit(firstResponse));

        // Changing either the rule or the responseType schema invalidates the contract fingerprint
        val endpointRuleChanged = MockEndpoint.builder("GET", "/rates/{base}/{quote}")
                .responseType(FxRate.class)
                .rule("Return USD/EUR 0.85")
                .build();
        val keyRuleChanged = MemoKey.from(
                "fx", endpointRuleChanged, req, ResponseSchemas.schemaFor(FxRate.class), mapper);
        assertThat(store.lookup(keyRuleChanged)).isInstanceOf(MemoLookup.Stale.class);

        val endpointSchemaChanged = MockEndpoint.builder("GET", "/rates/{base}/{quote}")
                .responseType(FxRateV2.class)
                .rule("Return USD/EUR 0.92")
                .build();
        val keySchemaChanged = MemoKey.from(
                "fx", endpointSchemaChanged, req, ResponseSchemas.schemaFor(FxRateV2.class), mapper);
        assertThat(store.lookup(keySchemaChanged)).isInstanceOf(MemoLookup.Stale.class);
    }
}
