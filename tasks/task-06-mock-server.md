# Task 06 — `inquisitor-mock`: LLM-authored dependency mocks

Stub the **third-party dependencies the app under test (AUT) calls outward** —
an FX-rate feed, a compliance-reporting API, an asset-search service — for both
local development (`bootRun`) and scenario suites (`@Harness` / `ScenarioExecutor`).
Mocks are **authored in natural language + a Java response type and materialised
by an LLM**, stabilized with canonical-request memoization, and replayable from
committed cassettes with zero LLM calls in CI.

> Status: **🚧 in progress — Phase 1 (`inquisitor-mock` core) implemented (2026-12-16); Phases 2 & 3 pending.** Design notes and
> trade-offs live in [`docs/notes-mock-server.md`](../docs/notes-mock-server.md).
> Modules `inquisitor-mock` and `inquisitor-mock-starter` remain unpublished /
> experimental until validated end to end (`docs/decisions.md`).

## Why (and why not WireMock)

WireMock/MockServer handle fixed stubs fine, but per-case stubbing doesn't scale:
every new scenario or filter combination becomes another `stubFor(...)` with
path/query matchers, priorities, and hardcoded JSON templates. The value of
`inquisitor-mock` is **not** another static matcher DSL — it is:

1. **Authoring dependency behavior in natural language + Java types**, matching how
   Inquisitor scenarios are authored.
2. **Lifecycle separation**: explore live with an LLM locally (`on-miss: generate`),
   persist responses to reviewed cassette files, and run deterministic CI tests
   offline (`on-miss: fail`, zero LLM required).
3. **Zero-config Spring wiring + harness/evaluation integration**: each mock
   upstream binds an ephemeral port, injects its base URL into the AUT's properties
   automatically, and exposes recorded outbound calls to the actor and evaluation
   judge.

---

## Core Design & Resolved Sharp Edges

### 1. Authoring API: Fluent Java `@Bean` DSL + YAML lifecycle policy

Code owns **types and rules** (compile-time safe, refactor-friendly, IDE-navigable);
`application.yml` owns **runtime policy** (storage, miss behavior, mock LLM config).

```java
@Configuration(proxyBeanMethods = false)
@Profile({"local", "unitTest"})
class DemoMocksConfig {

    @Bean
    MockUpstream fxUpstream() {
        return MockUpstream.http("fx")
                .bindUrlTo("demo.fx.base-url")
                .endpoint(HttpMethod.GET, "/rates/{base}/{quote}", FxRateResponse.class, """
                    Return realistic spot FX rates for standard 3-letter ISO-4217 currency pairs
                    (for example USD/EUR around 0.92, EUR/USD around 1.09, USD/GBP around 0.79).
                    Ensure base and quote in the response match the path variables.
                    Return HTTP 404 if either currency code is unknown or not 3 uppercase letters.
                    """)
                .build();
    }

    @Bean
    MockUpstream complianceUpstream() {
        return MockUpstream.http("compliance")
                .bindUrlTo("demo.compliance.base-url")
                .endpoint(HttpMethod.POST, "/reports/large-transfer", ComplianceReceipt.class, """
                    Accept transfer reports with amount >= 10000 and return HTTP 201 with status
                    "ACCEPTED" and a deterministic receiptId derived from the transferId.
                    Return HTTP 400 if transferId is blank or amount is negative.
                    """)
                .build();
    }
}
```

### 2. HTTP transport: JDK `HttpServer` + virtual threads (`inquisitor-mock`)

- Built on `com.sun.net.httpserver.HttpServer` (`jdk.httpserver`) bound to
  `127.0.0.1` port `0` (one ephemeral port per `MockUpstream`, so the AUT calls
  clean root paths like `/rates/USD/EUR` with no prefix rewriting) and backed by
  `Executors.newVirtualThreadPerTaskExecutor()`.
- **Why `jdk.httpserver`:** zero external dependencies, <2 ms startup/shutdown,
  no Servlet/Jetty/Netty/Kotlin classpath bloat, and no Jackson 2 transitive clash
  with Spring Boot 4's Jackson 3 (`tools.jackson`).
- Path-template matching (`/rates/{base}/{quote}`) extracts path variables cleanly
  without requiring Spring MVC on the `inquisitor-mock` classpath.

### 3. Response envelope vs. typed 2xx body (`MockHttpResponse`)

A mock rule must be able to return non-2xx statuses (`404`, `400`, `429`, `503`)
even when the endpoint declares a 2xx Java type like `FxRateResponse.class`.

- Materialized envelope:
  `record MockHttpResponse(int status, Map<String, String> headers, @Nullable JsonNode body)`
- **Schema validation rule:**
  - When `status` is `2xx` (other than `204 No Content`) and `responseType` is
    present: `body` MUST deserialize cleanly into `responseType` via Jackson 3
    (`ObjectMapper`). The prompt includes the JSON Schema generated for
    `responseType`.
  - When `status >= 400` or `status == 204`: `body` is **not** forced into
    `responseType` (may be `null` or an error JSON object / RFC 9457
    `ProblemDetail`).
- **Materialization & bounded repair:** following Task 16's lesson on open models,
  materialize the envelope via a `respond(status, headers, body)` tool call (or
  JSON-schema structured response) and validate locally. If deserialization into
  `responseType` fails on a `2xx` status, perform **at most 1 repair turn** feeding
  the validation error back to the mock model before failing with a clear mock
  diagnostic.

### 4. Separation of Strategy and Lifecycle (`MemoStore`)

- **Strategy (MVP):** Live LLM generation (`GenerativeResponder`). Corpus selection
  is deferred until live + cassette replay is measured in practice.
- **Lifecycle policy (`inquisitor.mock.*`):**

  | Preset | `memo.storage` | `on-miss` | Behavior |
  |---|---|---|---|
  | Live + session memo (default) | `memory` | `generate` | Calls mock LLM on first hit; caches in memory for server lifetime |
  | Live + persistent memo / record | `file` | `generate` | Reads cassette on hit; generates & writes cassette file on miss |
  | Replay-only (CI) | `file` | `fail` | Serves from committed cassettes only; **never instantiates/calls an LLM**; fails loudly on miss or stale fingerprint |

- **Canonical request key:**
  - `upstream` name + HTTP `method` + normalized `path`
  - sorted query-parameter multimap
  - headers explicitly opted into matching (`matchHeaders(...)`, empty by default so
    incidental headers like `User-Agent`, `Host` with random port, or trace headers
    never bust cassettes)
  - canonicalized JSON request body (sorted object keys) or UTF-8 text
  - SHA-256 **contract fingerprint** of `(normalized rule text + responseType JSON schema)`
    so editing a rule or Java record flags stale cassette entries instead of
    silently replaying outdated fixtures.
- Existing cassette files are never silently overwritten on a hit; stale-fingerprint
  entries fail clearly in `on-miss: fail` mode.

### 5. Zero-config URL wiring into the AUT (`inquisitor-mock-starter`)

Unlike `DemoDbAutoConfiguration` (which relies on Boot's `JdbcConnectionDetails`),
arbitrary user HTTP clients (`@ImportHttpServices`, `@ConfigurationProperties`,
`@Value("${demo.fx.base-url}")`) resolve directly from the Spring `Environment`.

- `MockUpstream` servers start early via a lifecycle manager bean initialized from
  a `DynamicPropertyRegistrar` / early `ConfigurableEnvironment` property source
  (`inquisitorMockUpstreams`) **before** `@ConfigurationProperties` and
  `@ImportHttpServices` bind each `bindUrlTo(...)` property.
- Works identically in `./gradlew :inquisitor-demo:bootRun` (`local` profile),
  regular `@SpringBootTest` JUnit tests, and `@Harness` scenario suites.

### 6. Strict module independence + `@ConditionalOnClass` harness/evaluation bridge

`inquisitor-mock` has **zero dependency on `inquisitor-harness`** (so consumers can
run mocks in `bootRun` or non-Inquisitor `@SpringBootTest` tests without pulling the
test harness onto the runtime classpath).

- Every `MockUpstream` records all inbound calls into an `InteractionRecorder`
  (`upstream`, `method`, `path`, `query`, redacted headers, request `body`, response
  `status`, response `body`, `cacheHit` vs `generated`, timestamp).
- When `inquisitor-harness` is present on the classpath
  (`@ConditionalOnClass(ScenarioExecutionCallback.class)`), `inquisitor-mock-starter`
  activates two automatic bridges:
  1. **`MockInteractionsTool` (`ToolCallback` bean — `mockInteractions`):** lets the
     actor query recorded outbound calls made by the AUT (filtered by `upstream`,
     optional `method` and `pathPrefix`). Because it is a `ToolCallback` bean,
     `inquisitor-harness-evaluation-starter`'s `RecordingToolCallback` automatically
     records its calls and payloads into the judge's `ToolCallRecord` trace — zero
     coupling between `inquisitor-mock` and `inquisitor-harness-evaluation`.
  2. **Scenario-boundary spy reset (`ScenarioExecutionCallback`):** clears
     `InteractionRecorder` on `scenarioStarted(...)` (not JUnit `@BeforeEach`, which
     would wipe calls between `@Scenario` `@TestTemplate` step invocations!) while
     keeping `MemoStore` intact across scenarios.

### 7. Independent Mock LLM configuration

```yaml
inquisitor:
  mock:
    enabled: true
    on-miss: generate              # generate (default) | fail (replay-only, no LLM needed)
    memo:
      storage: memory              # memory (default) | file
      directory: build/inquisitor/mock-cassettes
    llm:
      model: ${INQUISITOR_MOCK_MODEL:}
      base-url: ${INQUISITOR_MOCK_BASE_URL:}   # falls back to spring.ai.openai.base-url
      api-key: ${INQUISITOR_MOCK_API_KEY:}     # falls back to spring.ai.openai.api-key
```

- Uses a dedicated, isolated `ChatClient` (no shared chat memory or harness/judge
  advisors).
- When `on-miss: fail`, no `OpenAiChatModel` / `ChatClient` is required or created.
- When `inquisitor.mock.llm.{base-url,model}` are omitted in local `bootRun`, falls
  back to `spring.ai.openai.*` so a developer with a single local model server can
  still run out of the box, while multi-model setups point `INQUISITOR_MOCK_*` at an
  independent model.

---

## Implementation Plan (Phased)

### Phase 1 — `inquisitor-mock` core library

- Dependencies: `inquisitor.java-conventions` / Spring AI `ChatClient` + Jackson 3
  (`tools.jackson`), `jdk.httpserver`, JSpecify `@NullMarked`. No Spring Boot
  starter or `inquisitor-harness` dependency.
- Domain & DSL (`io.inquisitor.mock`):
  - `MockUpstream`, `MockEndpoint<T>`, `MockHttpRequest`, `MockHttpResponse`,
    `RecordedInteraction`, `InteractionRecorder`.
  - Path template matcher (`/rates/{base}/{quote}` → `Map<String, String> pathVars`).
- Memoization & cassettes (`io.inquisitor.mock.memo`):
  - `MemoKey` + canonical request normalizer + SHA-256 contract fingerprint.
  - `MemoStore` interface with `InMemoryMemoStore` and `FileCassetteMemoStore`
    (human-readable pretty-printed JSON files organized under `<directory>/<upstream>/`).
  - `MissPolicy` (`GENERATE`, `FAIL`).
- LLM responder (`io.inquisitor.mock.llm`):
  - `MockResponseGenerator` interface + `LlmMockResponseGenerator` (`ChatClient`,
    `respond` tool / schema prompt, Jackson 3 `2xx` body validation against
    `responseType`, 1 bounded repair retry).
- Embedded HTTP runtime (`io.inquisitor.mock.http`):
  - `JdkHttpMockServer` managing `HttpServer` on `127.0.0.1:0` with virtual threads,
    dispatching to `MockEndpoint` → `MemoStore` / `MockResponseGenerator` →
    `InteractionRecorder`, returning clear `501`/`502` diagnostic JSON on unmatched
    endpoints or replay-only cache misses.
- Unit tests:
  - Path/query/body canonicalization and fingerprint invalidation tests.
  - `InMemoryMemoStore` and `FileCassetteMemoStore` round-trip, miss, and stale-hash
    tests.
  - `JdkHttpMockServerTest` with a stub `ChatModel` verifying live generation,
    `2xx` schema repair retry, `404` non-typed error response, session memo hit
    (LLM called once across repeated requests), replay-only miss failure, and
    `InteractionRecorder` capture.

### Phase 2 — `inquisitor-mock-starter` & optional harness bridge

- `MockProperties` (`@ConfigurationProperties("inquisitor.mock")`).
- `InquisitorMockAutoConfiguration`:
  - Starts a `JdkHttpMockServer` per `MockUpstream` bean and registers each
    `bindUrlTo` property into `ConfigurableEnvironment` / `DynamicPropertyRegistrar`
    before client beans bind.
  - Configures the isolated mock `ChatClient` lazily / conditionally when
    `on-miss=generate`.
  - Cleanly stops servers on context close (`DisposableBean` / `SmartLifecycle`).
- `@ConditionalOnClass` harness bridge (`MockHarnessBridgeConfiguration`):
  - Registers `MockInteractionsTool` (`mockInteractions(upstream, method, pathPrefix)`)
    as a `ToolCallback` bean.
  - Registers `ScenarioExecutionCallback` clearing `InteractionRecorder` at
    `scenarioStarted`.
- Autoconfiguration tests (`ApplicationContextRunner`):
  - URL property binding into an `@HttpExchange` / `@ConfigurationProperties` bean.
  - Replay-only mode (`on-miss=fail`) starting and serving cassettes with **no**
    `ChatModel` configured.
  - Combined harness + evaluation starter test confirming `mockInteractions` calls
    appear in the evaluation judge's `ToolCallRecord` trace.

### Phase 3 — `inquisitor-demo` showcase (FX + Compliance) & fault detection

1. **Outbound dependencies in `inquisitor-demo` main sources:**
   - Flyway `V2__account_currency.sql`: adds `currency VARCHAR(3) NOT NULL DEFAULT 'USD'`
     to `accounts` (default `USD` keeps all existing scenarios backward-compatible;
     `CreateAccountRequest` accepts optional `currency`, defaulting to `"USD"`).
   - `FxClient` (`@HttpExchange` + `@ImportHttpServices`, bound to
     `${demo.fx.base-url}`): `GET /rates/{base}/{quote}` → `FxRateResponse`. Called
     by `AccountServiceImpl.transfer(...)` when source and destination account
     currencies differ (`credited = amount * rate`, rounded to 2 decimal places
     `HALF_UP`).
   - `ComplianceClient` (`@HttpExchange` + `@ImportHttpServices`, bound to
     `${demo.compliance.base-url}`): `POST /reports/large-transfer` →
     `ComplianceReceipt`. Called by `AccountServiceImpl.transfer(...)` when debit
     `amount >= 10000.00`.
2. **Zero-config mocks for `bootRun` and tests:**
   - Wire `inquisitor-mock-starter` + `DemoMocksConfig` (`fxUpstream` and
     `complianceUpstream`) so `./gradlew :inquisitor-demo:bootRun` works locally
     with zero manual upstream setup, and committed cassettes under
     `src/test/resources/mock-cassettes/` enable deterministic CI tests.
3. **Scenarios (`explicit`, `cucumber`, `intent`) & Fault Detection:**
   - `cross-currency-transfer.md`: opens a `USD` account and a `EUR` account,
     transfers USD → EUR, verifies source debited in USD and destination credited
     at the FX-converted EUR amount.
   - `large-transfer-reports-compliance.md`: executes a transfer ≥ `10000.00` (and
     a smaller transfer < `10000.00`), verifies via `mockInteractions` that the
     compliance API received a report only for the large transfer.
   - `Bug.COMPLIANCE_REPORT_SKIPPED` in `BuggyAccountServiceImpl` /
     `AccountServiceRouter`, wired into `FaultDetectionSuiteTest` and
     `FaultDetectionTests`.
   - Regular JUnit integration test (`DemoMockCassetteReplayTest`, ungated, runs in
     `./gradlew check`) exercising cross-currency transfer + compliance webhook in
     `on-miss: fail` replay-only mode with zero live LLM needed.

---

## Deferred / Out of Scope (v2+)

- **Fixed-corpus selection** (`matchingIds` + deterministic pagination/sort) —
  layered on once the live + cassette MVP is proven (`docs/notes-mock-server.md`).
- **Stateful / sequenced mocks** (503-then-200 retry sequences; mutable datasets).
- **Non-HTTP transports** (JMS / Kafka) — `MemoStore`, `MockResponseGenerator`, and
  `InteractionRecorder` stay transport-clean so messaging runtimes can reuse them
  later.
- **Maven Central publishing** of `inquisitor-mock*` — remains opt-out until API
  settles.

## Verification

- `./gradlew build` green across all modules (including ungated cassette replay
  integration tests in `inquisitor-demo`).
- `./gradlew :inquisitor-demo:bootRun` starts cleanly under `local` profile and
  serves cross-currency transfers + large-transfer compliance calls against the
  embedded mocks.
- Live `@Harness` + judge run (`ExplicitScenarioSuiteTest`, `CucumberScenarioSuiteTest`,
  `IntentScenarioSuiteTest`, `FaultDetectionSuiteTest`) passes the new FX and
  compliance scenarios with `GROUNDED` evaluations and catches
  `COMPLIANCE_REPORT_SKIPPED`.
