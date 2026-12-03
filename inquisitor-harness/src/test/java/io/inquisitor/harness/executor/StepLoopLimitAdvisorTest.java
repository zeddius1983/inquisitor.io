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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.val;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.prompt.Prompt;

class StepLoopLimitAdvisorTest {

    private final StepLoopLimitAdvisor advisor = new StepLoopLimitAdvisor(2);

    @Test
    void allowsTheLimitThenRefusesTheNextCall() {
        val counter = new AtomicInteger();
        val request = request(Map.of(StepLoopLimitAdvisor.MODEL_CALLS, counter));

        assertThat(advisor.before(request, null)).isSameAs(request);
        assertThat(advisor.before(request, null)).isSameAs(request);
        assertThatThrownBy(() -> advisor.before(request, null))
                .isInstanceOfSatisfying(StepLoopLimitExceededException.class,
                        e -> assertThat(e.limit()).isEqualTo(2));
        assertThat(counter).hasValue(3);
    }

    @Test
    void passesThroughARequestWithoutACounter() {
        val request = request(Map.of());

        for (int i = 0; i < 5; i++) {
            assertThat(advisor.before(request, null)).isSameAs(request);
        }
    }

    @Test
    void runsInsideTheToolLoopAndOutsideMemory() {
        assertThat(advisor.getOrder())
                .isGreaterThan(ToolCallingAdvisor.DEFAULT_ORDER)
                .isLessThan(ToolCallingAdvisor.DEFAULT_ORDER + 100);
    }

    @Test
    void rejectsANonPositiveLimit() {
        assertThatIllegalArgumentException().isThrownBy(() -> new StepLoopLimitAdvisor(0));
    }

    private static ChatClientRequest request(Map<String, Object> context) {
        return ChatClientRequest.builder().prompt(new Prompt("step")).context(context).build();
    }
}
