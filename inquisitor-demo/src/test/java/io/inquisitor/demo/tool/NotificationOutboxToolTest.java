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

package io.inquisitor.demo.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import io.inquisitor.demo.notification.Notification;
import io.inquisitor.demo.notification.NotificationOutbox;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import tools.jackson.databind.json.JsonMapper;

class NotificationOutboxToolTest {

    @Test
    void schemaExposesTheRecipientParameterName() {
        val tool = new NotificationOutboxTool(new NotificationOutbox());
        val callback = ToolCallbacks.from(tool)[0];
        val schema = JsonMapper.shared().readTree(callback.getToolDefinition().inputSchema());

        assertThat(callback.getToolDefinition().name()).isEqualTo("outboundNotifications");
        assertThat(schema.get("properties").propertyNames()).containsExactly("recipient");
    }

    @Test
    void returnsMatchingNotificationsAsJson() {
        val outbox = new NotificationOutbox();
        outbox.record(new Notification("Nadia", "Transfer sent: 250.00 USD",
                "You sent 250.00 USD to Omar (reference: ref-42).", "ref-42", Instant.parse("2026-12-15T12:00:00Z")));
        outbox.record(new Notification("Omar", "Transfer received: 250.00 USD",
                "You received 250.00 USD from Nadia (reference: ref-42).", "ref-42", Instant.parse("2026-12-15T12:00:00Z")));
        val tool = new NotificationOutboxTool(outbox);

        val nadiaJson = JsonMapper.shared().readTree(tool.outboundNotifications("Nadia"));

        assertThat(nadiaJson.isArray()).isTrue();
        assertThat(nadiaJson).hasSize(1);
        assertThat(nadiaJson.get(0).get("recipient").asString()).isEqualTo("Nadia");
        assertThat(nadiaJson.get(0).get("transferReference").asString()).isEqualTo("ref-42");
        assertThat(tool.outboundNotifications("Unknown")).isEqualTo("[]");
    }

    @Test
    void rejectsMissingRecipientAsAToolError() {
        val tool = new NotificationOutboxTool(new NotificationOutbox());

        assertThat(tool.outboundNotifications(null)).startsWith("Tool error: the recipient argument is missing.");
        assertThat(tool.outboundNotifications("   ")).startsWith("Tool error: the recipient argument is missing.");
    }
}
