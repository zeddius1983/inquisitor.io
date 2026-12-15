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

package io.inquisitor.demo.junit;

import io.inquisitor.demo.notification.NotificationOutbox;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * Clears the in-memory {@link NotificationOutbox} before each scenario suite class runs,
 * so notifications from an earlier suite sharing the same Spring context never leak into
 * the next. (Cleared per suite rather than per JUnit invocation because {@code @Scenario}
 * is a {@code @TestTemplate} whose steps share state within a scenario.)
 */
public class ClearOutboxExtension implements BeforeAllCallback {

    @Override
    public void beforeAll(ExtensionContext context) {
        SpringExtension.getApplicationContext(context).getBean(NotificationOutbox.class).clear();
    }
}
