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

import java.util.Arrays;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/**
 * Decorates the tools a {@link ToolCallbackProvider} gives the actor model, for example
 * to record each call (the optional evaluation module does this).
 *
 * <p>The harness starter applies every {@code ToolCallbackDecorator} bean to the tools of
 * each {@code ToolCallbackProvider} bean (MCP's included) when it builds the actor's
 * {@code ChatClient}. The provider beans themselves are left as they are, so code that
 * injects a provider by its concrete type, such as {@code SyncMcpToolCallbackProvider},
 * keeps working.
 */
@FunctionalInterface
public interface ToolCallbackDecorator {

    /** The callback to give the model in place of {@code callback}; may be {@code callback} itself. */
    ToolCallback decorate(ToolCallback callback);

    /**
     * A provider that returns {@code provider}'s callbacks decorated by {@code decorator}.
     * The delegate is asked on every call, so a provider whose tools change at runtime
     * keeps working.
     */
    static ToolCallbackProvider decorating(ToolCallbackProvider provider, ToolCallbackDecorator decorator) {
        return () -> Arrays.stream(provider.getToolCallbacks())
                .map(decorator::decorate)
                .toArray(ToolCallback[]::new);
    }
}
