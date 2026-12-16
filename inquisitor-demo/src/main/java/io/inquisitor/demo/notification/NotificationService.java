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

import java.time.Instant;

import lombok.RequiredArgsConstructor;
import lombok.val;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Notifies both account owners once a transfer commits.
 */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationOutbox outbox;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTransferCompleted(TransferCompleted event) {
        val sentAt = Instant.now();
        val amountText = event.amount().toPlainString() + " " + event.currency();

        outbox.record(new Notification(
                event.fromOwner(),
                "Transfer sent: " + amountText,
                "You sent " + amountText + " to " + event.toOwner()
                        + " (reference: " + event.reference() + ").",
                event.reference(),
                sentAt));

        outbox.record(new Notification(
                event.toOwner(),
                "Transfer received: " + amountText,
                "You received " + amountText + " from " + event.fromOwner()
                        + " (reference: " + event.reference() + ").",
                event.reference(),
                sentAt));
    }
}
