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

package io.inquisitor.mock.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.inquisitor.mock.MockEndpoint;
import io.inquisitor.mock.MockGenerationException;
import io.inquisitor.mock.MockHttpRequest;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class LlmMockResponseGeneratorTest {

    record FxRateResponse(String base, String quote, BigDecimal rate, @Nullable String note) {
    }

    record OrderDetails(String id, @Nullable String coupon) {
    }

    record LineItem(String sku, BigDecimal price) {
    }

    record OrderResponse(OrderDetails details, List<LineItem> items) {
    }

    record StrictPayload(int count, boolean active, String label) {
    }

    private static final MockEndpoint FX_ENDPOINT = new MockEndpoint(
            "GET",
            "/rates/{base}/{quote}",
            FxRateResponse.class,
            "Return { \"base\": {base}, \"quote\": {quote}, \"rate\": 0.92 } or 404 if unknown.",
            Set.of());

    private static final MockHttpRequest SAMPLE_REQUEST = new MockHttpRequest(
            "GET",
            "/rates/USD/EUR",
            Map.of("base", "USD", "quote", "EUR"),
            Map.of(),
            Map.of(),
            null);

    @Test
    void parsesValidFencedJsonEnvelopeAndHandlesLiteralBracesInRules() {
        val model = new ScriptedChatModel("""
                ```json
                {
                  "status": 200,
                  "headers": { "X-Rate-Source": "spot" },
                  "body": { "base": "USD", "quote": "EUR", "rate": 0.92 }
                }
                ```
                """);
        val generator = new LlmMockResponseGenerator(ChatClient.create(model));

        val response = generator.generate("fx", FX_ENDPOINT, SAMPLE_REQUEST);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.headers()).containsEntry("X-Rate-Source", "spot");
        assertThat(response.body()).isNotNull();
        assertThat(response.body().get("rate").decimalValue()).isEqualByComparingTo("0.92");
        assertThat(model.prompts).hasSize(1);
    }

    @Test
    void allowsNon2xxErrorResponseOnTypedEndpointWithoutForcing2xxSchema() {
        val model = new ScriptedChatModel("""
                {
                  "status": 404,
                  "headers": {},
                  "body": { "error": "Unknown currency ZZZ", "status": 404 }
                }
                """);
        val generator = new LlmMockResponseGenerator(ChatClient.create(model));

        val response = generator.generate("fx", FX_ENDPOINT, SAMPLE_REQUEST);

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.body()).isNotNull();
        assertThat(response.body().get("error").asString()).isEqualTo("Unknown currency ZZZ");
        assertThat(model.prompts).hasSize(1);
    }

    @Test
    void repairsMissingRequiredRecordFieldOrUnwrappedBodyInOneRetry() {
        // Attempt 1 omits required non-@Nullable 'rate'; Attempt 2 fixes it.
        val model = new ScriptedChatModel(
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "base": "USD", "quote": "EUR" }
                }
                """,
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "base": "USD", "quote": "EUR", "rate": 0.92 }
                }
                """);
        val generator = new LlmMockResponseGenerator(ChatClient.create(model));

        val response = generator.generate("fx", FX_ENDPOINT, SAMPLE_REQUEST);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isNotNull();
        assertThat(response.body().get("rate").decimalValue()).isEqualByComparingTo("0.92");
        assertThat(model.prompts).hasSize(2);
        assertThat(model.prompts.get(1).getInstructions().getLast().getText())
                .contains("missing required non-null field 'rate'");
    }

    @Test
    void failsCleanlyWhenRepairBudgetIsExhausted() {
        val model = new ScriptedChatModel(
                "{\"base\":\"USD\",\"quote\":\"EUR\",\"rate\":0.92}",
                "{\"status\":200,\"body\":{\"base\":\"USD\",\"quote\":\"EUR\",\"unknownField\":1}}");
        val generator = new LlmMockResponseGenerator(ChatClient.create(model));

        assertThatThrownBy(() -> generator.generate("fx", FX_ENDPOINT, SAMPLE_REQUEST))
                .isInstanceOf(MockGenerationException.class)
                .hasMessageContaining("attempt 1:")
                .hasMessageContaining("attempt 2:");
        assertThat(model.prompts).hasSize(2);
    }

    @Test
    void validatesRequiredFieldsInsideNestedRecordsAndCollections() {
        val orderEndpoint = new MockEndpoint(
                "GET",
                "/orders/{id}",
                OrderResponse.class,
                "Return order with details and line items",
                Set.of());
        val orderReq = new MockHttpRequest("GET", "/orders/42", Map.of("id", "42"), Map.of(), Map.of(), null);

        // Attempt 1 omits nested details.id; Attempt 2 fixes details.id and provides valid items.
        val nestedRecordModel = new ScriptedChatModel(
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "details": {}, "items": [{ "sku": "SKU-1", "price": 10.50 }] }
                }
                """,
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "details": { "id": "ord-42" }, "items": [{ "sku": "SKU-1", "price": 10.50 }] }
                }
                """);
        val generator = new LlmMockResponseGenerator(ChatClient.create(nestedRecordModel));

        val response = generator.generate("orders", orderEndpoint, orderReq);

        assertThat(response.status()).isEqualTo(200);
        assertThat(nestedRecordModel.prompts).hasSize(2);
        assertThat(nestedRecordModel.prompts.get(1).getInstructions().getLast().getText())
                .contains("missing required non-null field 'details.id'");

        // Also verify required fields inside collection elements (items[0].price) and null elements are rejected.
        val collectionItemModel = new ScriptedChatModel(
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "details": { "id": "ord-42" }, "items": [{ "sku": "SKU-1" }] }
                }
                """,
                """
                {
                  "status": 200,
                  "headers": {},
                  "body": { "details": { "id": "ord-42" }, "items": [null] }
                }
                """);
        val failingGenerator = new LlmMockResponseGenerator(ChatClient.create(collectionItemModel));

        assertThatThrownBy(() -> failingGenerator.generate("orders", orderEndpoint, orderReq))
                .isInstanceOf(MockGenerationException.class)
                .hasMessageContaining("items[0].price")
                .hasMessageContaining("null element at 'items[0]'");
    }

    @Test
    void rejectsLossyAndScalarCoercionsOn2xxTypedResponses() {
        val strictEndpoint = new MockEndpoint(
                "GET",
                "/stats",
                StrictPayload.class,
                "Return strict payload",
                Set.of());
        val req = new MockHttpRequest("GET", "/stats", Map.of(), Map.of(), Map.of(), null);

        // Attempt 1 returns fractional float 1.5 for int 'count'; Attempt 2 fixes it to integer 2.
        val floatToIntRepairModel = new ScriptedChatModel(
                "{\"status\":200,\"headers\":{},\"body\":{\"count\":1.5,\"active\":true,\"label\":\"ok\"}}",
                "{\"status\":200,\"headers\":{},\"body\":{\"count\":2,\"active\":true,\"label\":\"ok\"}}");
        val generator = new LlmMockResponseGenerator(ChatClient.create(floatToIntRepairModel));

        val repaired = generator.generate("metrics", strictEndpoint, req);
        assertThat(repaired.status()).isEqualTo(200);
        assertThat(repaired.body()).isNotNull();
        assertThat(repaired.body().get("count").intValue()).isEqualTo(2);
        assertThat(floatToIntRepairModel.prompts).hasSize(2);

        // Also reject string-to-int, string-to-boolean, and number-to-string scalar coercions
        for (val invalidBody : List.of(
                "{\"count\":\"42\",\"active\":true,\"label\":\"ok\"}",
                "{\"count\":1,\"active\":\"true\",\"label\":\"ok\"}",
                "{\"count\":1,\"active\":true,\"label\":123}")) {
            val strictGenerator = new LlmMockResponseGenerator(ChatClient.create(
                    new ScriptedChatModel(
                            "{\"status\":200,\"headers\":{},\"body\":" + invalidBody + "}",
                            "{\"status\":200,\"headers\":{},\"body\":" + invalidBody + "}")));
            assertThatThrownBy(() -> strictGenerator.generate("metrics", strictEndpoint, req))
                    .as("Expected rejection for coerced body: %s", invalidBody)
                    .isInstanceOf(MockGenerationException.class);
        }
    }

    private static final class ScriptedChatModel implements ChatModel {

        private final Deque<String> replies = new ArrayDeque<>();
        private final List<Prompt> prompts = new ArrayList<>();

        ScriptedChatModel(String... scriptedReplies) {
            replies.addAll(List.of(scriptedReplies));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            val next = replies.isEmpty() ? "" : replies.removeFirst();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(next))));
        }
    }
}
