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

import io.inquisitor.demo.notification.NotificationOutbox;
import io.inquisitor.harness.tool.InquisitorTool;
import io.inquisitor.harness.tool.ToolErrors;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import tools.jackson.databind.json.JsonMapper;

/**
 * Custom harness tool letting the actor inspect outbound transfer notifications recorded
 * in {@link NotificationOutbox} — a side effect that HTTP and SQL cannot see.
 *
 * <p>Annotated with {@link InquisitorTool @InquisitorTool}, so the harness starter picks
 * it up automatically and the evaluation starter records its calls for the judge.
 */
@InquisitorTool
@RequiredArgsConstructor
public class NotificationOutboxTool {

    private final NotificationOutbox outbox;

    @Tool(description = "List outbound notifications sent to a recipient (for example, transfer confirmations). "
            + "Returns a JSON array of matching notifications, each with recipient, subject, body, "
            + "transferReference and sentAt. Use this to verify whether a customer was notified.")
    public String outboundNotifications(
            @ToolParam(description = "recipient name (account owner), e.g. Nadia") @Nullable String recipient) {
        if (recipient == null || recipient.isBlank()) {
            return ToolErrors.PREFIX + "the recipient argument is missing. No lookup was performed. "
                    + "Call outboundNotifications again with recipient set to the owner's name, e.g. Nadia.";
        }
        val matches = outbox.findByRecipient(recipient);
        return JsonMapper.shared().writeValueAsString(matches);
    }
}
