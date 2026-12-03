# Task 17 — Per-step model-call limit

> Status: **✅ implemented (2026-12-03).** Applies in both verdict modes
> ([task 16](task-16-verdict-tool.md)). Decisions: default `25`, counting model calls.
> The counter key lives on the advisor (`StepLoopLimitAdvisor.MODEL_CALLS`) rather than
> in `TraceKeys`, because it is an advisor parameter, not a `ToolContext` entry.

## Why

Nothing in the harness bounds a step's tool loop. Spring AI's `ToolCallingAdvisor`
keeps calling the model for as long as each reply contains a tool call. In the
temperature-0.8 baseline (2026-12-02), Qwen3.8-27B looped on "Confirm the seeded
accounts":
- It sent the same two `GET` requests **34 times each, over 68 turns**, and every
  turn's reasoning said "All expectations are satisfied → PASS".
- It stopped only because the 16k context filled up: the prompt grew from 1.9k to
  16.3k tokens, the reply was cut off with `finish=length` and came back empty, and
  that became a synthetic FAIL after about 5 minutes.
- With a 64k context the same loop would have run about 4× longer, and it accounts
  for most of that run's 878k prompt tokens.

The limit is a **safety net, like a timeout**. It does not require any number of
tool calls and does not interpret scenario text, so scenario execution stays
LLM-only. The most a legitimate step needed in the measured runs was about 13
model calls.

## Design

- **Property:** `inquisitor.harness.step.max-model-calls`, default `25`, must be
  positive. It goes in a new `Step` record in `InquisitorHarnessProperties`, which
  keeps a source-compatible constructor, as for `Memory`.
- **Per-step counter:** `LlmStepRunner` creates a fresh counter per step (an
  `AtomicInteger`, mirroring the per-step tool-call ledger) and passes it as an
  advisor parameter, the same way `ChatMemory.CONVERSATION_ID` is passed today.
  It is a new key next to `TraceKeys`.
- **`StepLoopLimitAdvisor`** (in `inquisitor-harness`):
  - It is ordered inside the tool loop, after `ToolCallingAdvisor` and before the
    memory advisor (`ToolCallingAdvisor.DEFAULT_ORDER + 50`), so it runs on every
    model call of a step. Spring AI's `ToolCallingAdvisor` passes the same request
    context to each round, which carries the counter.
  - It increments the counter. Once the count goes past the limit, it throws
    `StepLoopLimitExceededException` instead of calling the model.
  - Without a counter in the context (e.g. a consumer's own `ChatClient` call), it
    passes the request through unchanged.
- **Synthetic FAIL:** `LlmStepRunner` catches `StepLoopLimitExceededException` and
  returns a synthetic FAIL: "The model made N model calls in this step without
  returning a verdict (limit `inquisitor.harness.step.max-model-calls`)."
  - The `StepRun` keeps the ledger filled so far, so the evaluation report shows
    the calls.
  - The judge skips it like any harness-made verdict.
  - A new `LlmStepRunnerCallback` default method, `stepLoopLimitReached(request,
    limit)`, lets the plain and Markdown loggers narrate it.
- **Starter:** register the advisor in `InquisitorHarnessAutoConfiguration`'s
  default advisor list, with the limit from properties.
- **Memory:** stopping mid-loop leaves the last tool call without a response in the
  conversation. That is acceptable: a FAIL ends the scenario (fail-fast), so no
  later step reads that conversation. Document this in a code comment.

### Alternatives considered
- **Subclassing `ToolCallingAdvisor`:** it has protected loop hooks, but this
  replaces Spring AI's auto-registered advisor and ties the harness to its
  internals.
- **Counting inside a tool decorator:** Spring AI's default tool-exception
  processing turns a tool's exception into an error message for the model, so the
  loop would continue.

## Steps

1. The `Step` properties record plus its compatible constructor, and the counter key.
2. `StepLoopLimitAdvisor` and `StepLoopLimitExceededException`.
3. `LlmStepRunner`: create the counter, pass it, catch the exception, fire the
   callback; plain and Markdown logger output.
4. Starter wiring.
5. Tests:
   - a fake `ChatModel` that always returns the same tool call → synthetic FAIL
     after exactly `max-model-calls` model calls, with the ledger and the callback
     fired;
   - a normal step under the limit → unchanged;
   - the property default and override;
   - the advisor without a counter passes through;
   - the counter is per step: a long earlier step doesn't count against the next.
6. Docs: README (next to the memory section) and a `docs/decisions.md` entry.

## Acceptance

A model that never stops calling tools is stopped at the configured limit with a
clear synthetic FAIL, in seconds rather than until the context fills. Normal steps
and both verdict modes are unaffected, and `./gradlew build` passes.

## Open questions (for review)

1. **Default `25`:** enough headroom over the ~13 observed? Lower stops runaways
   sooner; higher tolerates exploratory models.
2. **Units:** count *model calls* (proposed: one per round, easy to reason about)
   or *tool calls* (one round can contain several parallel calls)?
