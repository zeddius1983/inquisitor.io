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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import lombok.val;
import org.junit.jupiter.api.Test;

class PathTemplateTest {

    @Test
    void extractsMultiplePathVariables() {
        val template = PathTemplate.parse("/rates/{base}/{quote}");

        assertThat(template.match("/rates/USD/EUR"))
                .contains(Map.of("base", "USD", "quote", "EUR"));
        assertThat(template.match("/rates/USD/EUR/"))
                .contains(Map.of("base", "USD", "quote", "EUR"));
        assertThat(template.match("/rates/USD")).isEmpty();
    }

    @Test
    void decodesPercentEncodedPathVariablesWhilePreservingLiteralPlus() {
        val template = PathTemplate.parse("/customers/{name}");

        assertThat(template.match("/customers/Jackie%20C+Co"))
                .contains(Map.of("name", "Jackie C+Co"));
    }

    @Test
    void ordersMoreSpecificLiteralTemplatesBeforeVariableTemplates() {
        val wildcard = PathTemplate.parse("/accounts/{id}");
        val literal = PathTemplate.parse("/accounts/summary");

        val sorted = Stream.of(wildcard, literal).sorted().toList();

        assertThat(sorted).isEqualTo(List.of(literal, wildcard));
    }

    @Test
    void rejectsMalformedVariableSyntax() {
        assertThatThrownBy(() -> PathTemplate.parse("/accounts/{}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PathTemplate.parse("/accounts/id}"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
