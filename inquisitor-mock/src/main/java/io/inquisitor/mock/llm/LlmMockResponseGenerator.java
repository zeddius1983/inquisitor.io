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

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.inquisitor.mock.MockEndpoint;
import io.inquisitor.mock.MockGenerationException;
import io.inquisitor.mock.MockHttpRequest;
import io.inquisitor.mock.MockHttpResponse;
import io.inquisitor.mock.RecordedInteraction;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.type.LogicalType;

/**
 * {@link MockResponseGenerator} backed by an isolated Spring AI {@link ChatClient}.
 *
 * <p>Prompts are passed directly as {@link SystemMessage} and {@link UserMessage} instances
 * (never through a template renderer) so literal braces in endpoint path templates, rules,
 * or JSON examples are never misinterpreted as template placeholders.
 *
 * <p>Every model reply is parsed as an HTTP response envelope
 * ({@code status + headers + body}) and validated locally with Jackson 3. When the status
 * is {@code 2xx} (other than {@code 204}) and the endpoint declares a {@code responseType},
 * {@code body} is validated against that Java type (including unknown-property rejection
 * and non-{@code @Nullable} record component completeness). Non-2xx responses are not
 * forced into the 2xx body schema. At most one bounded repair retry is attempted on
 * validation failure.
 */
public class LlmMockResponseGenerator implements MockResponseGenerator {

    private static final Set<String> ALLOWED_ENVELOPE_KEYS = Set.of("status", "headers", "body");

    private static final String SYSTEM_PROMPT = """
            You are an HTTP dependency simulator for integration testing.
            Given an upstream endpoint's RULE, an optional 2XX RESPONSE BODY JSON SCHEMA, and an
            INBOUND HTTP REQUEST, generate the exact HTTP response to return.

            Respond with ONLY a single valid JSON object (no markdown prose, no explanation)
            using this exact envelope structure:
            {
              "status": 200,
              "headers": {},
              "body": ...
            }

            Rules:
            1. "status" MUST be an integer HTTP status code between 100 and 599.
            2. "headers" MUST be a JSON object mapping header names to string values (use {} when no special headers are needed).
            3. Follow the authored RULE faithfully using the request's path variables, query parameters, headers, and body.
            4. When "status" is 2xx (other than 204) and a 2XX RESPONSE BODY JSON SCHEMA is provided, "body" MUST strictly conform to that JSON schema: include every required field with a non-null value of the right type, and do not invent extra unknown fields.
            5. When "status" is 204, set "body" to null.
            6. When "status" is 4xx or 5xx, "body" does NOT need to match the 2xx body schema; return an appropriate JSON error object (for example {"error": "...", "status": 404}) or what the RULE specifies.
            """;

    private final ChatClient chatClient;
    private final JsonMapper strictMapper;
    private final int maxRepairAttempts;

    public LlmMockResponseGenerator(ChatClient chatClient) {
        this(chatClient, defaultStrictMapper(), 1);
    }

    public LlmMockResponseGenerator(ChatClient chatClient, JsonMapper strictMapper, int maxRepairAttempts) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
        this.strictMapper = Objects.requireNonNull(strictMapper, "strictMapper");
        if (maxRepairAttempts < 0) {
            throw new IllegalArgumentException("maxRepairAttempts must be >= 0");
        }
        this.maxRepairAttempts = maxRepairAttempts;
    }

    @Override
    public MockHttpResponse generate(String upstream, MockEndpoint endpoint, MockHttpRequest request) {
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");

        val schema = ResponseSchemas.schemaFor(endpoint.responseType());
        val messages = new ArrayList<Message>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        messages.add(new UserMessage(buildUserPrompt(upstream, endpoint, request, schema)));

        val errors = new ArrayList<String>();
        val totalAttempts = 1 + maxRepairAttempts;

        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            @Nullable String rawReply;
            try {
                rawReply = chatClient.prompt()
                        .messages(messages)
                        .call()
                        .content();
            } catch (RuntimeException e) {
                throw new MockGenerationException(
                        "Mock LLM call failed for " + upstream + " (" + endpoint.id() + "): " + e.getMessage(), e);
            }

            try {
                return parseAndValidate(rawReply, endpoint.responseType());
            } catch (ValidationException e) {
                errors.add("attempt " + attempt + ": " + e.getMessage());
                if (attempt < totalAttempts) {
                    messages.add(new AssistantMessage(rawReply == null ? "" : rawReply));
                    messages.add(new UserMessage(
                            "Your previous output was invalid: " + e.getMessage() + "\n"
                                    + "Return ONLY the corrected JSON envelope object "
                                    + "{\"status\": <int>, \"headers\": {}, \"body\": ...}."));
                }
            }
        }

        throw new MockGenerationException("Mock LLM failed to produce a valid response for "
                + upstream + " (" + endpoint.id() + ") after " + totalAttempts + " attempt(s): "
                + String.join(" | ", errors));
    }

    static String buildUserPrompt(
            String upstream,
            MockEndpoint endpoint,
            MockHttpRequest request,
            @Nullable String schemaJson) {
        val sb = new StringBuilder();
        sb.append("UPSTREAM: ").append(upstream).append('\n');
        sb.append("ENDPOINT: ").append(endpoint.id()).append('\n');
        sb.append("\nRULE:\n").append(endpoint.rule()).append('\n');

        if (schemaJson != null && endpoint.responseType() != null) {
            sb.append("\n2XX RESPONSE BODY TYPE: ").append(endpoint.responseType().getSimpleName()).append('\n');
            sb.append("2XX RESPONSE BODY JSON SCHEMA:\n").append(schemaJson).append('\n');
        }

        sb.append("\nINBOUND HTTP REQUEST:\n");
        sb.append("Method: ").append(request.method()).append('\n');
        sb.append("Path: ").append(request.path()).append('\n');
        sb.append("Path variables: ").append(request.pathVariables()).append('\n');
        sb.append("Query parameters: ").append(request.queryParams()).append('\n');
        sb.append("Headers: ").append(sanitizedHeaders(request.headers())).append('\n');
        sb.append("Body: ").append(request.body() == null || request.body().isEmpty() ? "<empty>" : request.body())
                .append('\n');
        return sb.toString();
    }

    private static Map<String, List<String>> sanitizedHeaders(Map<String, List<String>> headers) {
        val safe = new LinkedHashMap<String, List<String>>();
        headers.forEach((name, values) -> safe.put(
                name,
                RecordedInteraction.isSensitiveHeader(name) ? List.of(RecordedInteraction.REDACTED) : values));
        return safe;
    }

    MockHttpResponse parseAndValidate(@Nullable String rawReply, @Nullable Class<?> responseType)
            throws ValidationException {
        if (rawReply == null || rawReply.isBlank()) {
            throw new ValidationException("Model returned an empty response");
        }

        val cleaned = stripMarkdownFences(rawReply.strip());
        JsonNode root;
        try {
            root = strictMapper.readTree(cleaned);
        } catch (JacksonException e) {
            throw new ValidationException("Output is not valid JSON: " + e.getOriginalMessage());
        }

        if (!(root instanceof ObjectNode envelope)) {
            throw new ValidationException("Envelope must be a JSON object, got " + root.getNodeType());
        }

        val unknownEnvelopeKeys = new ArrayList<String>();
        for (val prop : envelope.properties()) {
            if (!ALLOWED_ENVELOPE_KEYS.contains(prop.getKey())) {
                unknownEnvelopeKeys.add(prop.getKey());
            }
        }
        if (!unknownEnvelopeKeys.isEmpty()) {
            throw new ValidationException(
                    "Envelope must only contain keys [status, headers, body], found unexpected keys "
                            + unknownEnvelopeKeys
                            + " (wrap the response payload inside the \"body\" field of the envelope)");
        }

        val statusNode = envelope.get("status");
        if (statusNode == null || !statusNode.isIntegralNumber() || !statusNode.canConvertToInt()) {
            throw new ValidationException("Envelope is missing required integer field 'status'");
        }
        val status = statusNode.asInt();
        if (status < 100 || status > 599) {
            throw new ValidationException("HTTP 'status' must be between 100 and 599, got " + status);
        }

        val headers = parseHeaders(envelope.get("headers"));
        var body = envelope.get("body");
        if (body != null && body.isNull()) {
            body = null;
        }
        if (status == 204 || status == 304) {
            body = null;
        }

        if (status >= 200 && status < 300 && status != 204
                && responseType != null && responseType != Void.class && responseType != void.class) {
            if (body == null) {
                throw new ValidationException(
                        "2xx response requires a non-null 'body' matching " + responseType.getSimpleName());
            }
            validateTypedBody(body, responseType);
        }

        return new MockHttpResponse(status, headers, body);
    }

    private static Map<String, String> parseHeaders(@Nullable JsonNode headersNode) throws ValidationException {
        if (headersNode == null || headersNode.isNull()) {
            return Map.of();
        }
        if (!(headersNode instanceof ObjectNode obj)) {
            throw new ValidationException("'headers' must be a JSON object mapping header names to string values");
        }
        val headers = new LinkedHashMap<String, String>();
        for (val prop : obj.properties()) {
            val headerName = prop.getKey();
            if (headerName.isBlank() || containsCrLf(headerName)) {
                throw new ValidationException("Invalid HTTP header name '" + headerName + "'");
            }
            val valNode = prop.getValue();
            if (valNode == null || valNode.isNull()) {
                continue;
            }
            if (!valNode.isString()) {
                throw new ValidationException(
                        "Header '" + headerName + "' value must be a JSON string, got " + valNode.getNodeType());
            }
            val headerValue = valNode.asString();
            if (containsCrLf(headerValue)) {
                throw new ValidationException("Header '" + headerName + "' value must not contain CR/LF");
            }
            headers.put(headerName, headerValue);
        }
        return headers;
    }

    private static boolean containsCrLf(String value) {
        return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
    }

    private void validateTypedBody(JsonNode body, Class<?> responseType) throws ValidationException {
        Object instance;
        try {
            instance = strictMapper.treeToValue(body, responseType);
        } catch (JacksonException e) {
            throw new ValidationException("2xx 'body' failed schema validation for "
                    + responseType.getSimpleName() + ": " + e.getOriginalMessage());
        }
        if (instance == null) {
            throw new ValidationException("2xx 'body' deserialized to null for " + responseType.getSimpleName());
        }
        val visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        validateRequiredFieldsRecursively(instance, null, responseType.getSimpleName(), "", visited);
    }

    private static void validateRequiredFieldsRecursively(
            Object value,
            @Nullable AnnotatedType declaredType,
            String rootTypeName,
            String path,
            Set<Object> visited) throws ValidationException {
        if (!visited.add(value)) {
            return;
        }

        val type = value.getClass();
        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            if (components == null) {
                return;
            }
            for (val component : components) {
                val fieldPath = path.isEmpty() ? component.getName() : path + "." + component.getName();
                Object fieldValue;
                try {
                    val accessor = component.getAccessor();
                    accessor.setAccessible(true);
                    fieldValue = accessor.invoke(value);
                } catch (ReflectiveOperationException ignored) {
                    continue;
                }
                if (fieldValue == null) {
                    if (!isNullableComponent(component)) {
                        throw new ValidationException("2xx 'body' for " + rootTypeName
                                + " is missing required non-null field '" + fieldPath + "'");
                    }
                } else {
                    validateRequiredFieldsRecursively(
                            fieldValue, component.getAnnotatedType(), rootTypeName, fieldPath, visited);
                }
            }
            return;
        }

        if (value instanceof Optional<?> optional) {
            if (optional.isPresent()) {
                validateRequiredFieldsRecursively(
                        optional.get(), typeArgument(declaredType, 0), rootTypeName, path, visited);
            }
            return;
        }

        if (value instanceof Iterable<?> iterable) {
            val elemType = typeArgument(declaredType, 0);
            val elemNullable = isNullableAnnotatedType(elemType);
            int index = 0;
            for (val element : iterable) {
                val elemPath = path + "[" + index + "]";
                if (element == null) {
                    if (!elemNullable) {
                        throw new ValidationException("2xx 'body' for " + rootTypeName
                                + " contains null element at '" + elemPath + "'");
                    }
                } else {
                    validateRequiredFieldsRecursively(element, elemType, rootTypeName, elemPath, visited);
                }
                index++;
            }
            return;
        }

        if (value instanceof Map<?, ?> map) {
            val keyType = typeArgument(declaredType, 0);
            val valType = typeArgument(declaredType, 1);
            val valNullable = isNullableAnnotatedType(valType);
            for (val entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    validateRequiredFieldsRecursively(
                            entry.getKey(), keyType, rootTypeName, path + "{key}", visited);
                }
                val entryPath = path + "[" + entry.getKey() + "]";
                if (entry.getValue() == null) {
                    if (!valNullable) {
                        throw new ValidationException("2xx 'body' for " + rootTypeName
                                + " contains null value at '" + entryPath + "'");
                    }
                } else {
                    validateRequiredFieldsRecursively(
                            entry.getValue(), valType, rootTypeName, entryPath, visited);
                }
            }
            return;
        }

        if (value instanceof Object[] array) {
            val elemType = declaredType instanceof AnnotatedArrayType arrType
                    ? arrType.getAnnotatedGenericComponentType()
                    : null;
            val elemNullable = isNullableAnnotatedType(elemType);
            for (int i = 0; i < array.length; i++) {
                val elemPath = path + "[" + i + "]";
                val element = array[i];
                if (element == null) {
                    if (!elemNullable) {
                        throw new ValidationException("2xx 'body' for " + rootTypeName
                                + " contains null element at '" + elemPath + "'");
                    }
                } else {
                    validateRequiredFieldsRecursively(element, elemType, rootTypeName, elemPath, visited);
                }
            }
        }
    }

    private static @Nullable AnnotatedType typeArgument(@Nullable AnnotatedType type, int index) {
        if (type instanceof AnnotatedParameterizedType parameterized) {
            val args = parameterized.getAnnotatedActualTypeArguments();
            return index < args.length ? args[index] : null;
        }
        return null;
    }

    private static boolean isNullableAnnotatedType(@Nullable AnnotatedType type) {
        return type != null && hasNullableAnnotation(type.getAnnotations());
    }

    private static boolean isNullableComponent(RecordComponent component) {
        return hasNullableAnnotation(component.getAnnotations())
                || hasNullableAnnotation(component.getAnnotatedType().getAnnotations())
                || hasNullableAnnotation(component.getAccessor().getAnnotations());
    }

    private static boolean hasNullableAnnotation(Annotation[] annotations) {
        for (val annotation : annotations) {
            if ("Nullable".equals(annotation.annotationType().getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    static String stripMarkdownFences(String text) {
        if (!text.startsWith("```")) {
            return text;
        }
        val firstNewline = text.indexOf('\n');
        if (firstNewline < 0) {
            return text;
        }
        var inner = text.substring(firstNewline + 1).strip();
        if (inner.endsWith("```")) {
            inner = inner.substring(0, inner.length() - 3).strip();
        }
        return inner;
    }

    private static JsonMapper defaultStrictMapper() {
        return JsonMapper.builder()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .withCoercionConfig(LogicalType.Textual, cfg -> {
                    cfg.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
                    cfg.setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
                    cfg.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
                })
                .build();
    }

    static final class ValidationException extends Exception {
        ValidationException(String message) {
            super(message);
        }
    }
}
