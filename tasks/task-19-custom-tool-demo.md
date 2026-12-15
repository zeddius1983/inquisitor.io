# Task 19 — Demo a custom tool, and make custom tools first-class

> Status: **✅ implemented (2026-12-15).** Gap 2 shipped in PR #37; Gap 1 (`@InquisitorTool`), demo notifications, custom tool, scenarios, and `TRANSFER_NOTIFICATION_SKIPPED` fault case implemented here.

## Why

The harness ships three tools (`httpRequest`, `sqlQuery`, `sqlScript`), and a consumer
can add their own. [Task 03](task-03-harness-mvp.md) made that a requirement, and the
starter aggregates every `ToolCallback` and `ToolCallbackProvider` bean into the actor's
`ChatClient`. But nothing shows how:
- `inquisitor-demo`, the reference consumer, has no custom tool;
- the README doesn't explain how to add one.

Real applications have side effects that HTTP and SQL can't see: emails, messages on a
broker, calls to a payment provider, audit logs. A scenario that must verify "the
customer was notified" needs a tool for that channel. The demo should show it end to
end, including in the evaluation report.

Reviewing the code for this task turned up two gaps:

1. **Plain `@Tool` beans are ignored.** Task 03 planned that "beans with `@Tool`
   methods" are picked up, but the starter only collects `ToolCallback` and
   `ToolCallbackProvider` beans. A consumer who writes a `@Component` with a `@Tool`
   method sees nothing happen, with no warning.
2. **Tools from a `ToolCallbackProvider` are not recorded for the judge.** The
   evaluation starter's `BeanPostProcessor` wraps `ToolCallback` beans in
   `RecordingToolCallback`, but not the callbacks a provider returns (including MCP's
   `SyncMcpToolCallbackProvider`). Their calls never reach the trace, so the judge sees
   a step that "made no calls" and rates a correct PASS CONTRADICTED. With
   `fail-on: contradicted` (task 18), **that correct step now fails**.

## Design

### The demo channel: transfer notifications
- The demo app notifies both account owners after a transfer, the way a real bank
  sends an email or push message. A `NotificationService` in `inquisitor-demo` main
  code "sends" each notification to an in-memory **outbox** (recipient, subject, body,
  transfer reference, timestamp). It is the stand-in for an email gateway.
- It is **not** exposed over HTTP and not stored in the database, so `httpRequest` and
  `sqlQuery` cannot see it. That is the point of the demo.
- `AccountServiceImpl.transfer` publishes a `TransferCompleted` application event; a
  listener sends the notifications. This keeps the service free of notification code,
  and the fault router keeps working.

### The custom tool (demo test sources)
- `NotificationOutboxTool` in `inquisitor-demo/src/test`, with one `@Tool` method:
  `outboundNotifications(recipient)`. Its parameter is a flat string, following the harness
  convention, and it returns the matching notifications as JSON.
- It is registered as a **`ToolCallback` bean**
  (`ToolCallbacks.from(new NotificationOutboxTool(outbox))[0]`), the same way the
  starter exposes its built-in tools. The evaluation starter then records it, and the
  judge sees its calls and responses.
- `@Tool` description and parameter names are written for the model. The harness system
  prompt is not changed: the model discovers the tool from its definition, so scenario
  execution stays LLM-only.

### The scenario
- `transfer-notifies-both-owners.md` in each style bucket that makes sense (`explicit`,
  `cucumber`, `intent`). It opens and funds two accounts, transfers money, then checks
  that each owner received exactly one notification naming the amount and the transfer
  reference returned by `POST /transfers`.
- The check only passes by calling `outboundNotifications`. The evaluation report then shows
  a custom tool in the trace next to `httpRequest`.

### Fault detection (optional, see open questions)
- A fourth `Bug`, `TRANSFER_NOTIFICATION_SKIPPED`: the transfer succeeds but no
  notification is sent. Only the custom tool can catch it, which proves the tool takes
  part in the oracle, not just the trace.

### Gap 1: plain `@Tool` beans
Pick one option (open question 1):
- **(a) Document it.** The README shows the `ToolCallback`-bean registration, and the
  starter logs a WARN at startup for any bean that has `@Tool` methods but is not
  exposed as a `ToolCallback`, so the mistake is no longer silent.
- **(b) Pick them up.** The starter collects beans whose class has `@Tool` methods and
  wraps them with `ToolCallbacks.from(...)`. This means scanning every bean's methods at
  startup, and it would also register `@Tool` beans the application uses for its own
  AI features, which the harness should probably not expose to the actor.
- **(c) An opt-in marker.** A harness annotation, e.g. `@InquisitorTool` on the class,
  that the starter picks up and wraps. It is explicit and scoped to the harness, but it
  is new API.

Recommendation: **(c)**. It keeps the "add one annotation" feel of the rest of the
harness and doesn't expose unrelated tools. The starter would expose the marked beans
through one `ToolCallbackProvider` bean, so with the gap-2 fix the evaluation starter
records their calls like any other tool's.

### Gap 2: recording provider tools — ✅ done in 0.8.1 (with task 20)
- Implemented differently from the first plan: wrapping `ToolCallbackProvider` beans in a
  `BeanPostProcessor` would break code that injects a provider by its concrete type
  (`SyncMcpToolCallbackProvider`). The harness starter now applies `ToolCallbackDecorator`
  beans to each provider's tools when it builds the actor `ChatClient`, and the evaluation
  starter contributes the recording decorator. See
  [task 20](task-20-tool-argument-validation.md#implementation-notes-2026-12-04).
- This covers MCP tools too. Callbacks that are already recording are not wrapped twice.

## Steps

1. **Demo app:**
   - `TransferCompleted` event, published by `AccountServiceImpl.transfer` (and passed
     through by the buggy implementation);
   - `NotificationService`, its listener and the in-memory outbox;
   - unit tests for the listener and outbox.
2. **Custom tool** in demo test sources, registered as a `ToolCallback` bean for the
   scenario suites; a test that its schema exposes `recipient` and that the outbox is
   cleared between scenarios (or that queries are scoped by recipient, so leftovers
   from earlier scenarios don't match).
3. **Scenarios:** `transfer-notifies-both-owners.md` per bucket, wired into
   `ScenarioSuite`.
4. **Gap 2:** wrap `ToolCallbackProvider` beans for recording; tests in the evaluation
   starter (a provider's callback is recorded, nothing is wrapped twice).
5. **Gap 1:** the option chosen in review, with tests.
6. *(Optional)* **`TRANSFER_NOTIFICATION_SKIPPED`** in `Bug`, `BuggyAccountServiceImpl`,
   `FaultDetectionTests` and `FaultDetectionSuiteTest`.
7. **Docs:**
   - README: a "Custom tools" section with the registration, the flat-string parameter
     advice, and that the evaluation judge sees custom tools;
   - `docs/decisions.md` entries for gap 1 and gap 2;
   - CLAUDE.md: the demo's custom tool in the scenario-layout note;
   - roadmap row.

## Measurement

Nemotron actor, Qwen3.8-27B judge, `tool` verdict mode, with `fail-on: contradicted`:
- the new scenario, a few runs per bucket: the actor calls `outboundNotifications`, the
  report shows the call in the trace, and the judge rates the check GROUNDED;
- before the gap-2 fix, the same scenario with the tool registered through a
  `ToolCallbackProvider`: expect CONTRADICTED and a failed step, which documents the bug;
- with the optional bug enabled: the scenario fails at the notification step.

## Acceptance

- The demo has a custom tool that reaches a channel HTTP and SQL cannot see, and a
  scenario that passes only by using it.
- The evaluation report shows the custom tool's calls, and the judge rates them
  against the trace.
- Custom tools supplied through a `ToolCallbackProvider` are recorded for the judge.
- A `@Tool` bean is either picked up or no longer silently ignored, per the review.
- `./gradlew build` passes.

## Open questions (for review)

1. **Plain `@Tool` beans:** (a) document plus WARN, (b) pick up every `@Tool` bean, or
   (c) an opt-in `@InquisitorTool` marker (recommended)? **Decided (2026-12-15): (c) `@InquisitorTool` (meta-annotated `@Component`, also valid on `@Bean` factory methods).**
2. **Fault-detection case:** add `TRANSFER_NOTIFICATION_SKIPPED` now (step 6), or keep
   this task to the demo and the two gaps? **Decided (2026-12-15): yes, include `TRANSFER_NOTIFICATION_SKIPPED`.**
3. **Demo channel:** transfer notifications (proposed), or another one, e.g. an FX-rate
   provider the app calls out to (which overlaps with the planned `inquisitor-mock`,
   task 06)? **Decided (2026-12-15): transfer notifications (`NotificationService` + in-memory `NotificationOutbox` + `NotificationOutboxTool`).**
4. **Release:** gap 2 is a fix and could ship on its own as a patch before the rest of
   the task. Split it out? **Decided (2026-12-04): yes, gap 2 ships in 0.8.1 with
   [task 20](task-20-tool-argument-validation.md).**
