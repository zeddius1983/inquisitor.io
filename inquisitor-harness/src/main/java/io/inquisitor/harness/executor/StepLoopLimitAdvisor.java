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

package io.inquisitor.harness.executor;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;

/**
 * Stops a step whose tool loop runs away: once a step has made {@code maxModelCalls}
 * model calls, the next one is refused with a {@link StepLoopLimitExceededException}.
 *
 * <p>Spring AI's {@link ToolCallingAdvisor} keeps calling the model for as long as each
 * reply contains a tool call. This advisor is ordered inside that loop, so it runs once
 * per model call. It counts on the per-step counter {@link LlmStepRunner} passes as the
 * {@link #MODEL_CALLS} advisor parameter; Spring AI copies the request context into every
 * round of the loop. A request without a counter (any {@code ChatClient} call that is not
 * a harness step) passes through unchanged.
 *
 * <p>It is a safety net, like a timeout: it never requires a number of calls and does not
 * read the scenario.
 */
public final class StepLoopLimitAdvisor implements BaseAdvisor {

    /** The advisor parameter holding the step's {@link AtomicInteger} model-call counter. */
    public static final String MODEL_CALLS = "inquisitor.stepModelCalls";

    /**
     * Inside the tool loop, and outside the chat-memory advisor, so a refused call is never
     * written to the conversation.
     */
    public static final int ORDER = ToolCallingAdvisor.DEFAULT_ORDER + 50;

    private final int maxModelCalls;

    /**
     * @param maxModelCalls the most model calls one step may make; must be positive
     */
    public StepLoopLimitAdvisor(int maxModelCalls) {
        if (maxModelCalls <= 0) {
            throw new IllegalArgumentException("maxModelCalls must be positive: " + maxModelCalls);
        }
        this.maxModelCalls = maxModelCalls;
    }

    /** The most model calls one step may make. */
    public int maxModelCalls() {
        return maxModelCalls;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        if (request.context().get(MODEL_CALLS) instanceof AtomicInteger counter
                && counter.incrementAndGet() > maxModelCalls) {
            throw new StepLoopLimitExceededException(maxModelCalls);
        }
        return request;
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
