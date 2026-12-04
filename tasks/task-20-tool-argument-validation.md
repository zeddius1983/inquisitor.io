# Task 20 — Validate tool arguments, and let the actor retry a bad call

> Status: **✅ implemented (2026-12-04), measurement pending.** Ships in 0.8.1 together with
> gap 2 of [task 19](task-19-custom-tool-demo.md).

## Why

A model sometimes calls a harness tool without a required argument. A GLM-5.3 run
dropped `method` from `httpRequest`, and the tool threw a runtime exception. A weaker
model may do this more often, and how often depends on the scenario. So far only the
`explicit` bucket has been measured, and its fenced requests spell out the method and
path. `cucumber` and `intent` scenarios leave more for the model to work out.

What happens today when `method` is missing (traced through Spring AI 2.0.0):
1. `MethodToolCallback` binds the missing argument as `null`. `HttpRequestTool`
   then throws a `NullPointerException` at `method.strip()`. A missing `path` fails
   the same way a few lines later, and a missing `sql` or `script` fails inside the
   SQL tools.
2. Spring AI's `DefaultToolExecutionExceptionProcessor` (with the default
   `spring.ai.tools.throw-exception-on-error=false`) returns the exception message as
   the tool result. The model reads
   `Cannot invoke "String.strip()" because "method" is null`.

The step is not aborted, and the model could call again. But:
- **The message is Java, not guidance.** It doesn't say what is missing or which
  values are allowed, so a weak model guesses, gives up, or rules the step FAIL as if
  the application had misbehaved.
- **The run log doesn't show it.** The exception is thrown before
  `HttpRequestLogger.requestStarted`, and Spring AI logs tool exceptions only at DEBUG.
- **The judge doesn't see it.** `RecordingToolCallback` records a call after the
  delegate returns, so a call that throws never reaches the trace. The judge then rates
  the step against a trace with the failed attempt missing.
- **Unknown values are not caught.** `HttpMethod.valueOf("FETCH")` accepts any
  string, so a misspelled method goes to the application, which answers 405. The model
  can't tell its own mistake from an application fault.

The llmctl logs on this machine (1,337 `httpRequest` calls with named arguments,
Gemma, Qwen3.8, Nemotron and Qwen4) have no missing or unknown `method` or `path`. The
GLM run isn't in them. So this is rare with the models tested so far, but it does
happen, and the cost when it does is a confusing step result.

## Can the actor retry a failed call?

**Yes, and it should be the model that retries, not the harness.** Spring AI's tool
loop already gives the model another turn after every tool result. A failed call is
just a tool result. What's missing is an error the model can act on, and a rule that
says to act on it:
- the tool returns a clear **tool error** naming the bad argument and the allowed values;
- the system prompt says that a tool error means the call never reached the
  application, so fix the arguments and call again, and that a tool error is not
  evidence about the application;
- `inquisitor.harness.step.max-model-calls` (task 17) already bounds the retries.

**The harness doesn't re-execute calls itself:**
- it can't fix a missing argument, because it doesn't know what the model meant;
- re-sending a failed write (POST, `sqlScript`) could apply it twice;
- retrying transport errors (connection refused, timeouts) would hide a flaky
  application, which is what the test should catch. Those errors keep being returned
  as data, as today.

This keeps scenario execution LLM-only: the harness validates its own tool inputs,
and the model decides what to do next.

## Design

### Tool errors as data
- A shared format for errors in the tool's own input, distinct from application
  responses:
  `Tool error: <what is wrong>. The request was not sent. Call <tool> again with <fix>.`
  Example: `Tool error: "method" is missing. The request was not sent. Call httpRequest
  again with method set to one of GET, POST, PUT, PATCH, DELETE.`
- `HttpRequestTool` checks, before anything else:
  - `method` is present and one of GET, POST, PUT, PATCH, DELETE (decision 1);
  - `path` is present and starts with `/`; a path without it is a tool error, not
    silently fixed (decision 2);
  - `target` names a registered target. The registry's `IllegalArgumentException`
    becomes a tool error that lists the known names.
- `SqlTool` checks `sql` is present and the datasource name resolves. `SqlScriptTool`
  checks `script` is present and the datasource resolves. An unknown script already
  returns a message listing the available scripts; it moves to the same format.
- Each harness tool also catches any unexpected `RuntimeException` at its boundary and
  returns `Tool error: <Type>: <message>`, so a harness bug can't reach the model as a
  bare stack-trace message or escape the logger.

### Logging
- `HttpRequestLogger.requestRejected(...)` and the existing
  `SqlLogger.statementFailed(...)`, with plain and Markdown implementations: one line
  naming the tool, the bad arguments as the model sent them, and the error.

### The trace (evaluation)
- `RecordingToolCallback` records a call that throws: the record's result is the
  exception message, and the exception is rethrown unchanged, so Spring AI's processor
  still decides what the model sees. This covers **custom tools** too, which don't
  share the harness tools' validation.
- With the harness tools returning tool errors as data, their failed calls are recorded
  anyway; the catch is for everything else.

### System prompt
One rule under "Tool usage rules", in both verdict modes:
> If a tool result starts with "Tool error", the call never reached the application.
> Correct the arguments as the error says and call the tool again. A tool error is
> never evidence for or against an expectation.

### Analysis script
`scripts/analyze-actor-traffic.py` counts tool results that start with `Tool error`,
and tool calls missing a required argument (from the tool definitions in the request),
per step: whether the model retried, and whether the retry succeeded.

## Steps

1. Tool-error format (a small package-private helper in `tool/`), and validation in
   `HttpRequestTool`, `SqlTool` and `SqlScriptTool`.
2. Boundary catch in the three tools.
3. `HttpRequestLogger.requestRejected` with plain/Markdown implementations; SQL tools
   use `statementFailed`.
4. `RecordingToolCallback` records a throwing call.
5. The system-prompt rule (both modes); update `HarnessSystemPromptTest` if it pins
   the text.
6. Tests:
   - each tool, each missing or bad argument → a tool error, nothing sent or
     executed (a `MockRestServiceServer`/stub target sees no request; the database
     sees no statement);
   - an unknown method no longer reaches the application;
   - a valid call is unchanged;
   - the boundary catch turns an unexpected exception into a tool error;
   - `RecordingToolCallback` records a throwing delegate and rethrows;
   - a starter-level test with a scripted fake `ChatModel` (`VerdictToolModeTest.ScriptedChatModel`, as `StepLoopLimitTest` uses):
     the first reply calls `httpRequest` without `method`, the second calls it
     correctly, then a verdict → the step passes, the app saw one request, the trace
     holds both calls, and chat memory holds the tool error.
7. Analysis-script checks.
8. Docs: README "Tools" section (tool errors and retries), `docs/decisions.md` (the
   model retries, the harness doesn't), CLAUDE.md if the tool notes change.

## Measurement

Qwen4-35B-A3B actor, Nemotron judge, `tool` mode:
- `CucumberScenarioSuiteTest` and `IntentScenarioSuiteTest`, two runs each, before and
  after the change. These buckets haven't been measured yet. Count tool errors, retries
  and recovered steps with the analysis script.
- If a GLM-5.3 build is available, the same runs with it as the actor, since it's the
  model that showed the bug.
- Expect no change on `explicit`: 0 bad arguments in 152 steps today.

## Acceptance

- A missing or invalid argument to a harness tool returns a tool error that names the
  argument and the allowed values; nothing reaches the application or the database.
- The model can retry within the step, and a step that recovers passes.
- Failed calls appear in the run log and in the evaluation trace, for custom tools too.
- Valid calls behave exactly as before.
- `./gradlew build` passes.

## Decisions (review, 2026-12-04)

1. **HTTP methods:** the documented five (GET, POST, PUT, PATCH, DELETE). Anything
   else is a tool error. HEAD and OPTIONS can be added later if a scenario needs them.
2. **Path without a leading `/`:** a tool error; the harness doesn't guess.
3. **Release:** 0.8.1, together with task 19's gap 2 (tools from a
   `ToolCallbackProvider` recorded for the judge). Both are evaluation-trace fixes.

## Implementation notes (2026-12-04)

- **Logging:** no new `HttpRequestLogger` method. A rejected call is logged through
  the existing `requestFailed` (and `statementFailed` for SQL), with the arguments as
  the model sent them and `?` for a missing one, so the logger interfaces don't change.
- **Error text:** the messages name arguments without quotes ("the method argument is
  missing"). Spring AI JSON-encodes a tool's `String` result, so quotes would reach the
  model escaped as `\"method\"`.
- **`sqlScript`:** its existing messages for an invalid, unknown or ambiguous script name
  now start with `Tool error: `, and a call with an unknown datasource no longer throws.
- **Gap 2 (task 19) design change:** replacing `ToolCallbackProvider` beans in the
  `BeanPostProcessor` would break code that injects a provider by its concrete type, which
  Spring AI's own docs recommend for `SyncMcpToolCallbackProvider`. Instead, the core has a
  `ToolCallbackDecorator` interface; the harness starter applies every decorator bean to
  each provider's tools when it builds the actor `ChatClient`, and the evaluation starter
  contributes the recording decorator. A consumer's own `ChatClient` bean doesn't get
  provider tools recorded (it does still get `ToolCallback` beans recorded, as before).
- **Analysis script:** reports tool calls missing a required argument (from each tool's
  schema in the request) and tool errors, with whether the model retried and recovered.

## Measurement and follow-up (2026-12-04)

Qwen3.5-4B (Q8_0) actor, Nemotron-3.5-Bolt judge, `ExplicitScenarioSuiteTest`, `tool`
mode, alternating main (v0.8.0) and this PR:

| Run | Tests | Judge | Missing args | Tool errors |
|---|---|---|---|---|
| main 1 | 38/38 | 37 GROUNDED, 1 CONTRADICTED | 0 | 0 |
| PR 1 | 38/38 | 37 GROUNDED, 1 CONTRADICTED | 0 | 0 |
| main 2 | 38/38 | 37 GROUNDED, 1 CONTRADICTED | 0 | 0 |
| PR 2 | 38/38 | 38 GROUNDED | 0 | 1, recovered |
| PR + retry rule 1 | 38/38 | 37 GROUNDED, 1 CONTRADICTED | 0 | 1, recovered |
| PR + retry rule 2 | 38/38 | 38 GROUNDED | 0 | 2, recovered |
| PR + retry rule 3 | 37/38, 1 FAIL | 37 GROUNDED | 0 | 0 |
| PR + retry rule + tool convention 1 | 38/38 | 38 GROUNDED | 0 | 0 |
| PR + retry rule + tool convention 2 | 38/38 | 38 GROUNDED | 0 | 0 |

- **The retry path worked once, as designed.** In PR 2 the model sent a `TRUNCATE`
  statement to `sqlScript`, got `Tool error: Invalid SQL script name ...: it must be a
  .sql file.`, and two seconds later ran it with `sqlQuery`. The step passed, and the
  judge rated it GROUNDED.
- **No missing arguments** in 152 steps; the explicit scenarios spell out every request.
- **Judge false positive on a corrected attempt.** Every run, "Confirm every account
  exists" first looked up `?owner=Jackie%20C` (found nothing, as the space was encoded
  twice) and then `?owner=Jackie C` (found the account). The PASS was correct, but the
  judge ruled it CONTRADICTED in 3 of 4 runs. Fix: the judge prompt now says a failed,
  empty or rejected call the agent repeated correctly is superseded by the later one
  (see `docs/decisions.md`).
- The analysis script counts a tool error as recovered when any later call in the step
  succeeds, since the model may switch tools to recover.
- **The retry rule alone wasn't enough.** With it, the judge still contradicted the
  `Jackie%20C` retry once in two passing runs, now calling the raw `Jackie C` "a
  different request than the step instruction specifies": it never sees the actor's tool
  conventions, so it took `%20` for the correct form. In the third run the actor encoded
  all three owners, didn't retry, and failed the step on a bug that doesn't exist; the
  judge rated that FAIL GROUNDED. The judge prompt now also states that `httpRequest`
  takes raw paths and encodes them itself. The general fix, giving the judge every tool's
  description, is [task 21](task-21-judge-sees-tool-descriptions.md).
- **With the tool-convention sentence**, the `Jackie%20C` retry step was GROUNDED in
  both runs (2 of 2), and both runs were fully grounded. Before: CONTRADICTED in 4 of the
  6 runs where the actor passed it.
- Tool errors: 4 in the PR runs (the model sent a statement to `sqlScript`), all
  recovered with `sqlQuery` within the step and rated GROUNDED.
