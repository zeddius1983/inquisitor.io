# inquisitor.io

[![build](https://github.com/zeddius1983/inquisitor.io/actions/workflows/build.yml/badge.svg)](https://github.com/zeddius1983/inquisitor.io/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.inquisitor/inquisitor-bom)](https://central.sonatype.com/namespace/io.inquisitor)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![site](https://img.shields.io/badge/site-inquisitor.io-fe8019?logo=firefox&logoColor=white)](https://inquisitor.io)
[![donate](https://img.shields.io/badge/donate-BTC%20%C2%B7%20USDT-d3869b?logo=bitcoin&logoColor=white)](https://inquisitor.io/#donate)

**LLM-driven integration testing for Spring applications.**

*AI-powered API testing · natural language integration testing.*

Write your integration tests as human-readable markdown scenarios. An
LLM-backed harness (built on [Spring AI](https://spring.io/projects/spring-ai))
reads each scenario, drives your running application through real HTTP and SQL,
and verifies the outcome — step by step.

Inquisitor ships as a Spring Boot 4 starter: add one test dependency, annotate a
test class, and drop your scenarios under `src/test/resources/scenarios/`.

```markdown
# Transfer between accounts

## Open two accounts
**Intent:** create a source and a destination account
...

## Move money
**Intent:** transfer 50 from the first account to the second
...

**Expected response**
- the source balance is reduced by 50
- the destination balance is increased by 50
```

```java
@Harness
@SpringBootTest(webEnvironment = RANDOM_PORT)
@RequiresLlm
class ScenarioSuiteTest {
    @Scenario void transferBetweenAccounts() {}
}
```

Each `## Step` is reported as its own sub-test (like a parameterized test's
invocations); the first failing step fails and the rest are skipped.
`@RequiresLlm` skips the suite when no model is configured, so it stays out of a
plain CI build (see [Building](#building)).

## How it works

- You describe **intent** and **expected outcome** in markdown — not request
  bodies and assertions in code.
- The harness hands the scenario to an LLM with two tools: `httpRequest` (drives
  your app over HTTP) and `sqlQuery` (inspects the database). The model decides
  what to call and judges each step's result.
- All steps in a scenario share one conversation, so an id created in step 1
  flows naturally into step 3 — no templating or regex.

> [!WARNING]
> **An LLM drives and judges these tests, and LLMs are non-deterministic.** A
> scenario can pass on one run and fail on the next, and a verdict is only as
> trustworthy as the model behind it. Treat Inquisitor as a complement to
> deterministic tests, not a replacement, and review failures before acting on
> them — a red step may be a real regression, model flakiness, or an ambiguous
> scenario.

## Modules

| Module | Role |
|--------|------|
| `inquisitor-harness` | Core scenario execution; Spring AI `ChatClient` orchestration. Parses markdown scenarios (flexmark) and drives the app. |
| `inquisitor-harness-starter` | Spring Boot autoconfiguration for the harness. |
| `inquisitor-harness-junit` | JUnit 5 layer: `@Harness` on the class + one `@Scenario` method per scenario, each step a sub-test. |
| `inquisitor-harness-junit-starter` | Autoconfiguration for the JUnit layer — the single dependency a consumer needs. |
| `inquisitor-harness-openapi` / `-starter` | Optional OpenAPI discovery: injects your app's spec into the prompt so scenarios can be natural-language intent. Off unless enabled. |
| `inquisitor-harness-evaluation` / `-starter` | Optional step evaluation (LLM-as-judge): a separate judge model scores each verdict against the recorded tool trace. Off unless enabled. |
| `inquisitor-harness-evaluation-report` | Writes the evaluation report (HTML by default; markdown/json selectable) when a report directory is configured. Shipped by the evaluation starter; excludable for score-only runs. |
| `inquisitor-logback-markdown` | Reusable Flexmark-backed `%mdMsg` and `%mdEvent` Logback converters for ANSI-styled console Markdown. |
| `inquisitor-logback-markdown-starter` | Automatic shared or marker-only Markdown rendering for compatible Spring Boot Logback consoles. |
| `inquisitor-bom` | Platform BOM aligning the Inquisitor module versions. |
| `inquisitor-demo` | Banking REST demo app + scenario tests; the reference consumer. |

`inquisitor-mock` / `inquisitor-mock-starter` are reserved for a future mock
server and not yet implemented.

## Getting started

The libraries run on **Java 21+** (building this repo itself needs a Java 26
toolchain — see [Building](#building)). Add the JUnit starter and the BOM to
your build (test scope):

```kotlin
repositories {
    mavenCentral()
    maven("https://repo.spring.io/milestone") // Spring AI 2.0.0-RC1, until its GA reaches Central
}

dependencies {
    testImplementation(platform("io.inquisitor:inquisitor-bom:<version>"))
    testImplementation("io.inquisitor:inquisitor-harness-junit-starter")
}
```

Point the harness at an OpenAI-compatible chat model via the standard
`spring.ai.openai.*` properties:

```yaml
spring:
  ai:
    openai:
      base-url: http://localhost:8000
      api-key: not-needed-for-local
      chat:
        model: <your-model>
```

Then write a `@Harness` test class with one `@Scenario` method per markdown file
under `src/test/resources/scenarios/`. The scenario file is resolved from the
method name (`transferBetweenAccounts()` → `transfer-between-accounts.md`) or set
explicitly with `@Scenario("classpath:scenarios/custom.md")`.

Scenario suites are gated by `@RequiresLlm` so they only run when a model is
switched on — see [Building](#building) for the `INQUISITOR_LLM_IT` gate.

## Chat memory

All steps of a scenario share one conversation. The memory records each step's
message, every tool call and tool response, and the verdict, so a later step can
reuse ids and compare against the real responses of earlier steps. The window keeps
the most recent messages:

```yaml
inquisitor:
  harness:
    memory:
      max-messages: 200 # default
```

A step takes at least three messages: the step, the verdict, and a call plus a
response for each tool call. Raise the limit for long scenarios, or the start of the
conversation — including the scenario description, which is sent with step 1 — drops
out of the window.

## Verdict mode

Each step ends with the model calling a `submitVerdict` tool (`tool` mode, the
default), so every turn of a step is a tool call and finishing is just a choice of
tool. This avoids a failure common with open models: answering in the wrong form,
e.g. repeating their previous tool call when they mean to finish (duplicate writes,
runaway loops) or leaving the outcome out of a plain-text verdict.

```yaml
inquisitor:
  harness:
    verdict:
      mode: tool          # tool (default) | structured-output — a plain-text JSON verdict
      tool-choice: auto   # auto (default) | required — no plain-text replies at all
```

On OpenAI-compatible models, `tool` mode also asks for one tool call per turn, and
`tool-choice: required` sends `tool_choice: "required"`. If the model submits several
verdicts in a step, the last one counts; if it ends without one, its text is parsed
as a verdict when possible, otherwise the step fails.

## Step model-call limit

Spring AI keeps calling the model for as long as each reply contains a tool call, so
a model that repeats a tool call would otherwise loop until its context fills up. The
harness stops a step after a fixed number of model calls and fails it:

```yaml
inquisitor:
  harness:
    step:
      max-model-calls: 25 # default
```

A model call is one round of the step's tool loop, however many tool calls the reply
holds. Steps in the demo suites need at most about 13. The stopped step is a FAIL that
says it hit the limit, so the scenario ends there.

## Tool errors and retries

Models sometimes call a tool without a required argument, or with one it can't use. The
built-in tools check their arguments before doing anything and return a **tool error**
the model can act on, instead of throwing:

```text
Tool error: the method argument is missing. The request was not sent. Call httpRequest
again with method set to one of GET, POST, PUT, PATCH, DELETE.
```

- `httpRequest` rejects a missing or unsupported `method` (GET, POST, PUT, PATCH and
  DELETE are supported), a missing `path` or one that doesn't start with `/`, and an
  unknown `target`. `sqlQuery` and `sqlScript` reject a missing statement or script name,
  an unknown `datasource`, and a script name they can't find.
- Nothing reaches the application or the database. The run log shows the rejected call.
- The system prompt tells the model that a tool error comes from the tool, not the
  application: correct the arguments and call again. The model retries within the step;
  the harness never re-sends a call itself. The step model-call limit bounds the retries.
- Responses from the application, 4xx and 5xx included, and connection failures are not
  tool errors. They are returned as before, because they are what the test is checking.

## Custom tools

Built-in tools cover HTTP and SQL, but real applications also have out-of-band side
effects — emails, broker messages, audit logs, external gateways. You can expose your own
tools to the actor in three ways:

1. **Annotate a bean with `@InquisitorTool`** (recommended):
   ```java
   @InquisitorTool
   class NotificationOutboxTool {
       @Tool(description = "List outbound notifications sent to a recipient as JSON.")
       public String outboundNotifications(
               @ToolParam(description = "recipient name, e.g. Nadia") String recipient) {
           ...
       }
   }
   ```
   `@InquisitorTool` is meta-annotated `@Component` (and also works on `@Bean` factory
   methods). Plain `@Tool` beans without `@InquisitorTool` are deliberately ignored so
   the application's own production AI tools are not exposed to the test actor.
2. **Expose a `ToolCallback` bean** (for example via `ToolCallbacks.from(...)`).
3. **Expose a `ToolCallbackProvider` bean** (including MCP's `SyncMcpToolCallbackProvider`).

Prefer flat `String` parameters with clear `@ToolParam` descriptions (compile with
`-parameters` so parameter names reach the schema), and return structured text or JSON.
When the evaluation starter is enabled, calls to custom tools from all three sources —
`@InquisitorTool` beans, `ToolCallback` beans, and `ToolCallbackProvider` beans — are
recorded automatically so the judge sees them in the trace. See
`inquisitor-demo`'s `NotificationOutboxTool` and `transfer-notifies-both-owners.md` for a
complete working example.

## Harness logging

Choose plain text (the default) or marker-tagged Markdown narration:

```yaml
inquisitor:
  harness:
    logging:
      format: markdown # plain | markdown
```

**Plain** keeps the output operational and compact: scenario and step lifecycle
at INFO, details at DEBUG. Enable the two narrow logger namespaces to see step,
tool, verdict, and evaluation diagnostics without framework-wide DEBUG logging:

```yaml
logging:
  level:
    io.inquisitor.harness.logging: DEBUG
    io.inquisitor.harness.evaluation.logging: DEBUG # when evaluation is enabled
```

**Markdown** emits the complete narrative at INFO as events tagged with the
portable `INQUISITOR_MARKDOWN` SLF4J marker: Powerline-style breadcrumbs for
scenario, step, model, progress, and status; HTTP and SQL tool calls with
syntax-highlighted payloads (JSON pretty-printed, authorization/cookie headers
redacted); judge results with model, score, and feedback. Rendering is optional
and layered:

- add no rendering dependency to keep readable raw Markdown in ordinary logs;
- add [`inquisitor-logback-markdown`](inquisitor-logback-markdown/README.md) and
  configure `%mdMsg{marked}` for manual Logback control;
- add
  [`inquisitor-logback-markdown-starter`](inquisitor-logback-markdown-starter/README.md)
  for automatic rendering: compatible console appenders switch to an exclusive
  marked-events-only stream (framework noise omitted), while file and structured
  appenders keep their existing behavior.

Colors use a muted Gruvbox Dark palette by default;
`inquisitor.logging.markdown.palette` selects `nord`, `catppuccin`, or
`tokyo-night`, and additional palettes plug in through the renderer module's
`MarkdownPaletteProvider` ServiceLoader SPI. Powerline caps want a patched font
with the Powerline symbol range; the underlying Markdown stays readable when
ANSI is disabled. The harness itself depends on neither optional Markdown module
and remains portable to other SLF4J backends.

> The harness is intended for tests against local services and logs HTTP bodies
> and SQL results without general-purpose content redaction. Use test data and
> test credentials; do not point verbose harness logging at production systems
> or production datasets.

## Optional: OpenAPI discovery

By default a scenario tells the model which endpoints to call. If your app exposes an
OpenAPI document, you can instead let the model **read the spec and choose the
endpoints itself**, so scenarios become pure natural-language intent — no paths or
request bodies.

Add the plugin starter and turn it on:

```kotlin
testImplementation("io.inquisitor:inquisitor-harness-openapi-starter")
```

```yaml
inquisitor:
  harness:
    openapi:
      enabled: true            # explicit opt-in
      # location:              # optional static spec (classpath:/file:/http:); omit to live-fetch
      # path: /v3/api-docs.yaml # live-fetch path appended to the app's base URL
      # target: app             # which registered HTTP target to fetch from
```

To enable discovery per test class instead of globally, annotate the class with
`@EnableOpenApiDiscovery` (use `@EnableOpenApiDiscovery(enabled = false)` to turn it
off for a subclass) — equivalent to the property but scoped to that class:

```java
@Harness(scenarioDir = "classpath:scenarios/")
@SpringBootTest(webEnvironment = RANDOM_PORT)
@EnableOpenApiDiscovery
class MyScenarioTest { ... }
```

When enabled, an `OpenApiAdvisor` fetches the spec (lazily, from the running app at
`/v3/api-docs.yaml` by default, or your `location`) and injects it into the system
prompt. It's an explicit opt-in, so if the spec can't be obtained the run **fails
fast** rather than silently proceeding without it. The module is fully optional —
remove the dependency and the harness behaves exactly as before. The demo's
`IntentScenarioSuiteTest` (scenarios under `scenarios/intent/`) shows it in
action.

> The spec is sent to the model. With a remote model, treat a large or sensitive API
> description accordingly.

## Optional: step evaluation (LLM-as-judge)

The actor model that drives your app also judges each step — and can occasionally
rubber-stamp a verdict it never really checked. The evaluation module puts a
**second, independent judge model** behind it: every verdict is re-scored against
the recorded HTTP/SQL tool trace, so you can measure how trustworthy your oracle
is instead of assuming it.

```kotlin
testImplementation("io.inquisitor:inquisitor-harness-evaluation-starter")
```

```yaml
inquisitor:
  harness:
    evaluation:
      enabled: true                    # explicit opt-in
      base-url: http://localhost:8001  # the judge's own endpoint
      model: <judge-model>             # ideally a different family from the actor
      # api-key:                       # falls back to spring.ai.openai.api-key
```

Use a genuinely separate judge — a different model family on its own server, not
a self-judge — for scores that mean something. When `inquisitor.report.dir` is
set, the test session also writes a step-by-step evaluation report there (HTML by
default, grouped by suite and scenario; markdown and json renderers are
selectable). The module is fully optional and removable without touching the
core.

The judge sees every call the actor made: the built-in tools, your own `ToolCallback`
beans, and the tools of `ToolCallbackProvider` beans, MCP's included. A call that fails
is recorded too, with its error. Provider beans are not replaced, so code that injects
one by its concrete type, such as `SyncMcpToolCallbackProvider`, keeps working. The
judge is told that the actor may retry: a failed or rejected call that the actor then
repeated correctly doesn't count against its verdict, but a claim built on the failed
result does. It is also told that `httpRequest` takes raw paths and encodes them
itself, so it doesn't mistake a correct `?owner=Jackie C` for a deviation from a
percent-encoded `Jackie%20C`.

By default the judge only scores: a verdict it disproves still passes the test. To let
it fail such a step, set `fail-on`:

```yaml
inquisitor:
  harness:
    evaluation:
      fail-on: contradicted # none (default) | contradicted | unsupported | partially-grounded
```

Each value is a threshold: a PASS the judge rules in that category or worse fails the
step, with the judge's findings as the reason, and the report marks it as overruled.

| `fail-on` | A PASS fails when the judge rules it |
|---|---|
| `none` (default) | never; the judge only scores |
| `contradicted` | CONTRADICTED: the trace disproves it, or a claimed call never happened |
| `unsupported` | UNSUPPORTED or CONTRADICTED: no tool result entails it |
| `partially-grounded` | anything but GROUNDED |

`contradicted` is the safe choice. The stricter levels also fail steps on the judge's
judgment calls, so a weaker judge model fails more correct steps. Nothing else changes
a verdict: a FAIL is never
turned into a PASS, and a judge error leaves the step alone. Set it in YAML rather
than through an environment variable, which Gradle's configuration cache can freeze.

## Building

Requires a Java 26 toolchain (Gradle provisions it) and, to run the demo,
Docker/Podman for Testcontainers.

```bash
./gradlew build                       # compile + test everything
./gradlew :inquisitor-demo:bootRun    # run the demo app (local profile)
```

Every push and PR is verified by the
[`build`](.github/workflows/build.yml) workflow (`./gradlew build` on a JDK 26
runner with Docker for Testcontainers).

The scenario suites that actually call an LLM are annotated `@RequiresLlm`, which
skips them unless a model is configured — so a plain `./gradlew build` stays green
without a running model. Enable them either way:

```bash
# environment variable (authoritative when set)
INQUISITOR_LLM_IT=true ./gradlew :inquisitor-demo:test

# or a JUnit configuration parameter (committable in junit-platform.properties,
# or passed as a system property) — the fallback when the env var is unset
./gradlew :inquisitor-demo:test -Dinquisitor.harness.llm.enabled=true
```

`@RequiresLlm` is `@Inherited`, so a suite hierarchy declares the gate once on its
base. Resolution order: `INQUISITOR_LLM_IT` env var → `inquisitor.harness.llm.enabled`
config parameter → disabled.

The demo's `local` profile starts a Postgres Testcontainer automatically
(`postgres:17-alpine`, reuse enabled) and runs Flyway migrations — no manual
database setup.

## Documentation

- [docs/roadmap.md](docs/roadmap.md) — what's done and what's next.
- [docs/decisions.md](docs/decisions.md) — the "why" behind the design choices.
- [AGENTS.md](AGENTS.md) — repository context and conventions (also used by AI
  coding agents working on this codebase).

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
