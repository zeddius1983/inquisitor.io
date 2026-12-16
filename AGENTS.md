# AGENTS.md

Stable, slow-changing context for working in this repo. For volatile details
(what's done, what's next) see [docs/roadmap.md](docs/roadmap.md). For the "why"
behind choices see [docs/decisions.md](docs/decisions.md).

## What this is

**Inquisitor** is an LLM-driven integration-testing tool. You write integration
tests as human-readable markdown scenarios; an LLM-backed harness (Spring AI)
drives the application under test and verifies the outcome. It ships as a Spring
Boot 4 starter so a consumer adds one test dependency and annotates a test class.

Base package: `io.inquisitor`. Group: `io.inquisitor`.

## Module map

| Module | Role |
|--------|------|
| `inquisitor-logback-markdown` | Reusable Flexmark-backed `%mdMsg` message and `%mdEvent` full-event Logback converters for ANSI-styled Markdown console messages, including Unicode bordered/aligned/wrapped GFM tables; manual integration, independent of the harness and Spring |
| `inquisitor-logback-markdown-starter` | Optional Spring Boot autoconfiguration that installs marker-aware Markdown conversion into compatible Logback `PatternLayout` console appenders; automatically uses a marker-only Powerline event stream for Markdown harness runs, leaves file/structured appenders unchanged |
| `buildSrc/` | Gradle convention plugins (`inquisitor.java-conventions`, `.spring-conventions`, `.publish-conventions`) |
| `inquisitor-harness` | Core scenario execution; Spring AI `ChatClient` orchestration. Parses markdown scenarios (flexmark) and drives the app. |
| `inquisitor-harness-starter` | Spring Boot autoconfiguration for the harness |
| `inquisitor-harness-junit` | JUnit 5 extension that runs scenarios as tests |
| `inquisitor-harness-junit-starter` | Autoconfiguration for the JUnit extension |
| `inquisitor-harness-openapi` / `inquisitor-harness-openapi-starter` | Optional OpenAPI/Swagger discovery: an `OpenApiAdvisor` injects the app's spec into the system prompt. Off unless `inquisitor.harness.openapi.enabled=true`; removable without touching the core |
| `inquisitor-harness-evaluation` / `inquisitor-harness-evaluation-starter` | Optional step evaluation (LLM-as-judge): a separate judge model scores each verdict against the real tool trace. Off unless `inquisitor.harness.evaluation.enabled=true`. The starter decorates the harness's `ToolCallback` beans (a `BeanPostProcessor` recording each call), records the tools of `ToolCallbackProvider` beans through a `ToolCallbackDecorator` (provider beans are never replaced: code injects MCP's by concrete type), and wraps the actor `StepRunner`; removable without touching the core (the trace seam — `TraceKeys`/`ToolCallRecord`/`StepRun`/`ToolCallbackDecorator` — lives in `inquisitor-harness`). The judge only scores unless `inquisitor.harness.evaluation.fail-on` (opt-in; default `none`; `contradicted` \| `unsupported` \| `partially-grounded`, a threshold) lets it fail a PASS it rules in that category or worse |
| `inquisitor-harness-evaluation-report` | The evaluation report: a `LauncherSessionListener` writes it — bucket-grouped, expectation-aware — when `inquisitor.report.dir` is set (the plugin's `evaluate` task sets it). Default format is multi-page HTML (`evaluation.html` → `groups/*.html` → `scenarios/*.html`, Gradle-report-style navigation, grouped by `Scenario.group` — the JUnit suite class; source-directory fallback standalone); `markdown` and `json` selectable via the task's `--report` option. Renderers are pluggable via `ServiceLoader` (`EvaluationReportRenderer`: `name()` + `render(report, dir)`). Shipped by the evaluation starter by default; excludable (`@ConditionalOnClass`-guarded registration) for score-only evaluation |
| `inquisitor-harness-gradle-plugin` | The `io.inquisitor.harness` Gradle plugin: an `evaluate` `Test`-type task that runs the scenario tests with the LLM gate (`INQUISITOR_LLM_IT`) + LLM-as-judge evaluation (`INQUISITOR_EVAL`) switched on; reporting is implicit — the task echoes the report headline from a root-suite `afterSuite` callback, which survives a red run. Selection is by JUnit tag (`includeTags("inquisitor")`, configurable via the `harness { tags }` DSL) — `@Scenario` is meta-annotated `@Tag("inquisitor")`, so every `@Scenario` method is selected automatically, no annotation on the test class. A standalone **included build** (`includeBuild` in `settings.gradle.kts`, so the demo resolves the plugin id like a real consumer; it can't use `buildSrc` conventions — the overlap is inlined). Not wired into `check`; its own `check` is hooked into the root `check` for CI; validated by a TestKit functional test; not yet published |
| `inquisitor-mock` / `inquisitor-mock-starter` | LLM-authored HTTP dependency mocks (`MockUpstream` fluent DSL, `JdkHttpMockServer` on virtual threads, canonical memo & cassette replay, `InteractionRecorder` spy); `inquisitor-mock` core implemented, `-starter` pending (unpublished) |
| `inquisitor-demo-db-starter` | Zero-config local Postgres via Testcontainers + Flyway |
| `inquisitor-demo` | Banking REST demo app + scenario tests; the reference consumer |

Consumer dependency direction (test scope):
`inquisitor-demo` → `inquisitor-harness-junit-starter` → `…-junit` →
`…-harness-starter` → `…-harness` → Spring AI.

The root project is a `java-platform` BOM published as `inquisitor-bom`.

## Build

- **Gradle 9.5.1** (Kotlin DSL), Java toolchain **26**. Configuration cache,
  build cache, and parallel builds are on (`gradle.properties`).
- Versions are centralized in `gradle/libs.versions.toml`. Add/upgrade deps
  there, not inline.
- Convention plugins live in `buildSrc`; module `build.gradle.kts` files apply
  one of them rather than repeating config. Spring modules apply
  `inquisitor.spring-conventions` (imports the Spring Boot + Spring AI BOMs).
- Library modules compile with `options.release = 21`. **`inquisitor-demo` is
  the exception**: it compiles with `release = 26` and `--enable-preview`
  (also passed to `test` and `bootRun`).
- Every module compiles with `-parameters` (set in `inquisitor.java-conventions`).
  Spring AI names `@Tool` parameters from it; without it the model sees
  `arg0..argN`. `ToolSchemaTest` guards this.

Common commands:

```bash
./gradlew build              # compile + test everything
./gradlew check              # tests + verification
./gradlew :inquisitor-demo:test       # run the demo's scenario suite
./gradlew :inquisitor-demo:bootRun    # run the demo app (local profile)
./gradlew :inquisitor-demo:evaluate   # tagged scenario suites with LLM gate + evaluation on
```

## Releasing

Versions are pre-1.0 semver: bump the **minor** for new features (additive public
API), the **patch** for fixes. The version lives in `gradle.properties`; bump it on
`main`, then push a `vX.Y.Z` tag — that triggers `.github/workflows/release.yml`,
which publishes the library modules + BOM to Maven Central. Then write the GitHub
release notes.

**Release notes cover the published public API only.** `inquisitor-demo` exists
purely to showcase the harness, so demo-app changes (new endpoints, scenarios, test
wiring) do **not** belong in release notes — describe only what a consumer pulls in:
the harness, JUnit, starter, and OpenAPI modules. Scope each note to what actually
landed between tags (`git log vPREV..vNEW`); don't re-list a feature that shipped in
an earlier tag.

## Running the demo

The `local` profile is active by default. The `inquisitor-demo-db-starter`
autoconfiguration starts a Postgres Testcontainer (`postgres:17-alpine`, reuse
enabled) under the `local`/`unitTest` profiles and wires it in via
`JdbcConnectionDetails` before Spring Boot's `DataSourceAutoConfiguration`.
Flyway migrations run from `classpath:db/migration`. No manual DB setup — just
`./gradlew :inquisitor-demo:bootRun`. Docker must be available for Testcontainers.

Scenario tests: a test class is annotated `@SpringBootTest(webEnvironment =
RANDOM_PORT)` + `@InquisitorTest(scenarioDirs = "classpath:scenarios/")`, and
the markdown files under `src/test/resources/scenarios/` are the test cases.

## Conventions

- Modern Java (libraries compile to `release = 21`, `inquisitor-demo` to `26`
  with preview): records, sealed interfaces + records for domain ADTs,
  pattern-matching `switch` expressions, `_` unnamed variables, virtual threads.
  Prefer blocking + virtual threads over reactive.
- Prefer immutable collections (`List.of()`, `Map.of()`, `Set.of()`,
  `List.copyOf()`), pure methods, and pragmatic functional style (`Optional`,
  streams, method references) without forcing it where a simple `if` or loop is
  clearer.
- **JSpecify** null safety: every `package-info.java` is `@NullMarked`; mark
  nullable params/returns with `@Nullable`. Return `Optional`, never `null`.
- **Spring Data JDBC** by default (not JPA). **Flyway** for migrations.
  Config in **`application.yml`** only (never `.properties`).
- **Lombok**: `val` for effectively-final locals, `@RequiredArgsConstructor`,
  `@Slf4j`, etc. Don't mark service beans `final` (breaks CGLIB proxies).
- **`RestTestClient`** for HTTP-layer tests (not MockMvc / WebTestClient /
  TestRestTemplate). **Testcontainers** for data-layer tests, not mocks.
- Spring Boot 4 / Framework 7 APIs: Jackson 3 (`tools.jackson`, not
  `com.fasterxml.jackson`); built-in `@Retryable` / `@ConcurrencyLimit` (no
  Resilience4j); `@ImportHttpServices` for HTTP clients; native API versioning
  via the `version` attribute (no `/v1/` paths).
- Prefer autoconfiguration over manual `@Bean` declarations.

## Source layout note

`inquisitor-harness` is implemented: `model/` (Scenario, Step, verdict records),
`parser/` (flexmark markdown → `Scenario`), `tool/` (`HttpRequestTool`, `SqlTool`,
`SqlScriptTool`, `@InquisitorTool` + named registries), `executor/` (`ScenarioExecutor`, the `StepRunner` seam +
`LlmStepRunner`, system prompts; `VerdictStrategy` selects the `submitVerdict`
verdict tool (the starter's default) or structured output, `inquisitor.harness.verdict.mode`;
`StepLoopLimitAdvisor` stops a step after `inquisitor.harness.step.max-model-calls`; the tools return bad arguments as a `ToolErrors` "Tool error: …" result the model retries from, never an exception). `inquisitor-harness-starter` autoconfigures it. The ergonomic
JUnit layer is implemented in `inquisitor-harness-junit` (`@Harness` on the test
class + one `@Scenario` method per scenario; `@Scenario` is a `@TestTemplate` that
reports one sub-test per step) and re-exported by
`inquisitor-harness-junit-starter`. The demo exercises both surfaces: the gated
`ScenarioTests` (standalone, JUnit-free contract) and the `@Harness`/`@Scenario`
suite (`ScenarioSuite`, bound to a style bucket by each subclass —
`ExplicitScenarioSuiteTest`, `CucumberScenarioSuiteTest`; `IntentScenarioSuiteTest`
for the natural-language bucket; includes the custom `@InquisitorTool`
`NotificationOutboxTool` exercising `transfer-notifies-both-owners.md`). Oracle calibration runs through `FaultDetectionTests`
(see below).

Harness run narration uses `inquisitor.harness.logging.format=plain|markdown`
(`plain` by default). Generic `LlmStepRunnerCallback`,
`EvaluationStepRunnerCallback`, and `ScenarioExecutionCallback` seams keep
formatting out of the runners; the shipped plain/Markdown loggers implement those
callbacks and are grouped under `logging.plain` and `logging.markdown`. Step-runner
callbacks and scenario callbacks compose in order through `andThen`; the harness
starter composes contributed actor callbacks with its selected logger, while the
evaluation starter chains `StepEvaluationRecorder`, contributed evaluation
callbacks, and the selected `EvaluationLoggerCallback`, leaving each runner with
one collaborator. Plain scenario and actor-step starts log only lifecycle data
(names, progress, and status); full Markdown scenario descriptions and step
instructions are exclusive to Markdown mode.
Markdown mode emits marker-tagged blocks, and rendering remains optional through
either Logback Markdown module. With the starter, the Markdown harness format
selects an exclusive compatible console: shipped diagnostics emit at INFO and marked
events remain subject to normal logger levels and user TurboFilters, while unmarked
console events are suppressed from Boot's early logging lifecycle without changing
file/structured appenders. Event bodies retain four spaces of indentation and are separated by
blank lines. Powerline and Markdown styles share a muted true-color Gruvbox Dark
palette by default; `inquisitor.logging.markdown.palette` can select Gruvbox,
Nord, Catppuccin Mocha, or Tokyo Night consistently across the early event header
and Markdown body. Third parties contribute named palettes through the base
module's `MarkdownPaletteProvider` ServiceLoader SPI, which remains available
before Spring bean creation. Powerline text maintains at least 4.5:1 contrast;
its base classifier knows only generic log/HTTP concepts, while the starter adds
judge-result vocabulary when Markdown harness mode is active.
`HttpRequestLogger` and `SqlLogger` have
plain/Markdown implementations; the former renders resolved target hostname, method,
path, status, redacted headers, and pretty-printed JSON payloads, while the latter
renders datasource, status, statement, and result without changing tool results.
A response advisor observes real actor/judge
calls and caches the first server-reported model per role. Markdown actor-step
breadcrumbs put the cached actor name first, reducing model paths to a filename
without `.gguf` and omitting that segment until it is resolved; the harness renders
no separate model preamble.

Demo scenarios live under `src/test/resources/scenarios/`, split by authoring style:
`explicit/` (prescriptive: fenced requests + bulleted asserts), `cucumber/` (Gherkin
Given/When/Then), and `intent/` (natural-language only), to gauge how a model copes
with different engineering styles. The same scenarios double as fault-detection
fixtures: they run against a deliberately buggy build — a `@Primary`
`AccountServiceRouter` that switches in `BuggyAccountServiceImpl` for an enabled
`Bug` — and the oracle is expected to report the failure (mutation testing). Two
suites do this: the standalone `FaultDetectionTests` (asserts the failure lands at
the exact step) and the ergonomic `FaultDetectionSuiteTest` (`@Harness` layer, via
`@Scenario(expect = FAIL)` + the demo's `@EnableBug`; asserts the scenario fails
somewhere). See `tasks/task-07-fault-detection.md` and
[docs/roadmap.md](docs/roadmap.md).
