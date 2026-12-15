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

package io.inquisitor.demo;

import java.math.BigDecimal;

import io.inquisitor.demo.junit.ClearOutboxExtension;
import io.inquisitor.harness.junit.RequiresLlm;
import io.inquisitor.harness.junit.Scenario;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.jdbc.Sql;

/**
 * The shared scenario suite, run through the ergonomic harness JUnit layer. Each
 * {@link Scenario @Scenario} method is one scenario (its markdown resolved from the
 * method name) and every {@code ## Step} is reported as its own sub-test.
 *
 * <p>The same set of scenarios is authored in two engineering styles — see
 * {@code scenarios/explicit} (structured, prescriptive) and
 * {@code scenarios/cucumber} (Gherkin Given/When/Then). This base holds the
 * scenario methods once; each concrete subclass binds them to one style bucket via
 * {@link io.inquisitor.harness.junit.Harness#scenarioDir()}, so we can compare how a
 * model copes with the two writing styles over identical scenarios.
 *
 * <p>Gated on the LLM; run with {@code INQUISITOR_LLM_IT=true}. The gate lives on this
 * base via {@link RequiresLlm @RequiresLlm} ({@code @Inherited}), so the concrete
 * subclasses inherit it — a plain {@code @EnabledIfEnvironmentVariable} here would
 * <em>not</em> gate them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@RequiresLlm
@ExtendWith(ClearOutboxExtension.class)
abstract class ScenarioSuite {

    @Scenario
    void accountNotFound() {}

    @Scenario
    void openAccountAndDeposit() {}

    @Scenario
    void openAccountsBulk() {}

    @Scenario
    void transferBetweenAccounts() {}

    /**
     * Verifies an out-of-band side effect (transfer notifications) that neither HTTP nor
     * SQL can see, using the demo's custom {@code outboundNotifications} tool.
     */
    @Scenario
    void transferNotifiesBothOwners() {}

    @Scenario
    void overdraftRejected() {}

    @Scenario
    void transactionHistory() {}

    @Scenario
    void databaseState() {}

    @Scenario
    void importAccounts() {}

    /**
     * Starts from accounts seeded by an {@link Sql @Sql} fixture. The fixture applies to
     * the scenario as a whole — once, before the first step — so the transfer made in one
     * step is still visible to the balance check in the next; re-seeding between steps
     * would reset the balances and fail the last step.
     */
    @Scenario
    @Sql("/fixtures/seeded-accounts.sql")
    void transferBetweenSeededAccounts() {}

    /**
     * Seeds its own data: the scenario tells the model to run the fixture script
     * {@code seeded-accounts.sql}, which it does through the SQL script tool (scripts are
     * looked up under {@code classpath:fixtures/}).
     */
    @Scenario
    void transferBetweenScriptSeededAccounts() {}

    /**
     * Parameterized: one run per CSV row, each reported as its own set of step sub-tests.
     * The values reach the model as a context block named after the method parameters;
     * the scenario text refers to them by name and is never rewritten.
     */
    @Scenario
    @CsvSource({"Grace, EUR, 250.00", "Heidi, GBP, 0.01"})
    void openAccountInCurrency(String owner, String currency, BigDecimal deposit) {}
}
