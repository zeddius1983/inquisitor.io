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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.stereotype.Component;

/**
 * Marks a Spring bean whose {@link org.springframework.ai.tool.annotation.Tool @Tool}
 * methods should be exposed to the Inquisitor actor model.
 *
 * <p>Opt-in by design: an application may have its own {@code @Tool} beans for
 * production AI features that the test harness must not expose. Annotate a class (this
 * annotation is meta-annotated with {@link Component @Component}) or a {@code @Bean}
 * factory method to opt it into the harness. The starter wraps every marked bean's
 * {@code @Tool} methods via a {@code ToolCallbackProvider}, so the optional evaluation
 * starter records their calls for the judge automatically.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
public @interface InquisitorTool {
}
