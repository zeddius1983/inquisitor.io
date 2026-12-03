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

import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tool schemas the model sees must carry the Java parameter names. Spring AI reads
 * them by reflection, which needs the {@code -parameters} compiler flag; without it every
 * parameter reaches the model as {@code arg0..argN}, distinguishable only by description.
 */
class ToolSchemaTest {

    @Test
    void httpRequestToolExposesNamedParameters() {
        assertThat(parameterNames(new HttpRequestTool(new HttpTargetRegistry())))
                .containsExactlyInAnyOrder("target", "method", "path", "body", "headers");
    }

    @Test
    void sqlToolExposesNamedParameters() {
        assertThat(parameterNames(new SqlTool(new DataSourceRegistry())))
                .containsExactlyInAnyOrder("datasource", "sql");
    }

    @Test
    void sqlScriptToolExposesNamedParameters() {
        assertThat(parameterNames(new SqlScriptTool(new DataSourceRegistry())))
                .containsExactlyInAnyOrder("datasource", "script");
    }

    @Test
    void submitVerdictToolExposesAnOutcomeEnumAndHidesTheToolContext() {
        val schema = JsonMapper.shared().readTree(
                ToolCallbacks.from(new SubmitVerdictTool())[0].getToolDefinition().inputSchema());

        assertThat(schema.get("properties").propertyNames())
                .containsExactlyInAnyOrder("outcome", "reasoning", "evidence");
        assertThat(schema.at("/properties/outcome/enum").valueStream().map(node -> node.asString()))
                .containsExactlyInAnyOrder("PASS", "FAIL");
        assertThat(schema.get("required").valueStream().map(node -> node.asString()))
                .containsExactlyInAnyOrder("outcome", "reasoning");
    }

    private static Iterable<String> parameterNames(Object tool) {
        val schema = ToolCallbacks.from(tool)[0].getToolDefinition().inputSchema();
        return JsonMapper.shared().readTree(schema).get("properties").propertyNames();
    }
}
