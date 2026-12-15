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

package io.inquisitor.demo.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;

import lombok.val;
import org.junit.jupiter.api.Test;

class NotificationServiceTest {

    @Test
    void notifiesBothOwnersWithAmountAndTransferReference() {
        val outbox = new NotificationOutbox();
        val service = new NotificationService(outbox);

        service.onTransferCompleted(new TransferCompleted(
                "ref-123", 1L, "Nadia", 2L, "Omar", new BigDecimal("250.00"), "USD", Instant.now()));

        assertThat(outbox.all()).hasSize(2);
        assertThat(outbox.findByRecipient("Nadia")).singleElement().satisfies(notification -> {
            assertThat(notification.recipient()).isEqualTo("Nadia");
            assertThat(notification.subject()).contains("250.00 USD");
            assertThat(notification.body()).contains("250.00 USD", "Omar", "ref-123");
            assertThat(notification.transferReference()).isEqualTo("ref-123");
        });
        assertThat(outbox.findByRecipient(" omar ")).singleElement().satisfies(notification -> {
            assertThat(notification.recipient()).isEqualTo("Omar");
            assertThat(notification.subject()).contains("250.00 USD");
            assertThat(notification.body()).contains("250.00 USD", "Nadia", "ref-123");
            assertThat(notification.transferReference()).isEqualTo("ref-123");
        });
        assertThat(outbox.findByRecipient("SomeoneElse")).isEmpty();

        outbox.clear();
        assertThat(outbox.all()).isEmpty();
    }
}
