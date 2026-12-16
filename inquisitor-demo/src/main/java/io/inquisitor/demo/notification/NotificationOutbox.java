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

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;

/**
 * In-memory outbox holding notifications "sent" by {@link NotificationService}.
 *
 * <p>Deliberately not exposed over HTTP and not stored in the database: the demo uses it
 * to represent an out-of-band side effect (email/push gateway) that only a custom harness
 * tool can inspect.
 */
@Component
public class NotificationOutbox {

    private final List<Notification> sent = new CopyOnWriteArrayList<>();

    public void record(Notification notification) {
        sent.add(notification);
    }

    public List<Notification> findByRecipient(String recipient) {
        String normalized = recipient.strip();
        return sent.stream()
                .filter(notification -> notification.recipient().equalsIgnoreCase(normalized))
                .toList();
    }

    public List<Notification> all() {
        return List.copyOf(sent);
    }

    public void clear() {
        sent.clear();
    }
}
