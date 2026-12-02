# Task 16 — Verdict as a tool (`submitVerdict`)

> Status: **✅ implemented and measured, including fault detection.** After the
> measurements, `tool` became the starter's default (decision 1 revised, 2026-12-02);
> `structured-output` remains available. Prototype
> behind a property; the default stays structured output until measurements justify
> a switch. A runaway tool loop is handled separately in
> [task 17](task-17-step-loop-limit.md).

## Why

The raw actor traffic (llmctl debug logs, Qwen3.8-27B, 2026-12-02) shows that the
remaining actor failures come from the **output form**, not the reasoning. In every
case the model's reasoning was right, but its output repeated the form of its
previous reply instead of matching what it had just decided:

| Failure | Reasoning | Output |
|---|---|---|
| Repeated tool call (≈4 per run, 1–2 of them writes) | "201 Created … All expected conditions are met." | an exact copy of the previous tool call |
| Verdict without `outcome` (1 in 2 runs) | "… Pass." | `{"evidence":[…],"reasoning":"…"}`, which became a synthetic FAIL |
| Skipped tool *(fixed by #28)* | "Need call HTTP tool … Let's do." | a verdict JSON |

At the moment a step "switches modes": it calls tools, then ends with free-text
JSON in a format described in the user message. The switch is exactly where Qwen
slips. If the verdict is **itself a tool call**, every turn has the same form and
finishing a step only means choosing a different tool name. If the verdict tool's
schema makes `outcome` a required enum, a missing outcome becomes impossible when
the server enforces the schema.

This keeps scenario execution LLM-only: the verdict is a tool the model chooses to
call. The harness doesn't interpret scenario text or require a number of calls.

## Design

### The verdict tool
- A `submitVerdict` tool (camelCase, like the other harness tools) with three parameters:
  - `outcome`: enum `PASS` | `FAIL`, required
  - `reasoning`: string, required
  - `evidence`: string, newline-separated, optional. Flat strings, like the other
    harness tools: local models mangle nested or array arguments.
- `returnDirect = true`, so Spring AI's `ToolCallingAdvisor` ends the tool loop
  when it is called; the result is never sent back to the model.
- The tool writes the typed `StepVerdict` into a **per-step verdict holder passed
  through `ToolContext`**, next to the existing tool-call ledger (a `TraceKeys`
  entry). `LlmStepRunner` reads the holder; it does not parse the returned text.
- It is **not a `ToolCallback` bean**. `LlmStepRunner` adds it to each step's
  request. This keeps it out of the evaluation starter's
  `RecordingToolCallback` decoration, out of the judge's tool trace and out of the
  report, and leaves the `ToolCallback`-bean contract unchanged.

### `LlmStepRunner`
- New mode `inquisitor.harness.verdict.mode=structured-output|tool`, default
  `structured-output`. That is today's behaviour, unchanged.
- In `tool` mode:
  - Call `.call().chatResponse()` instead of `.entity(StepVerdict.class)`. No
    format instructions are appended to the user message.
  - Outcomes after the call:
    - **Holder filled:** that is the verdict.
    - **Holder empty and the model ended with text:** for robustness, try parsing
      the text as a `StepVerdict`, as today. If that fails or has no outcome, it is
      a synthetic FAIL ("The model ended the step without calling
      submitVerdict.").
    - **Several verdicts in one step:** the last one wins, and a callback is
      notified.
- **Close the dangling call in memory.** With `returnDirect`, the assistant message
  holding the `submitVerdict` call is stored in memory, but no tool response
  follows it. Some OpenAI-compatible servers and chat templates reject a tool call
  that has no response in the next request. After the step, append a
  `ToolResponseMessage` for that call id (e.g. `"verdict recorded"`) to the
  conversation. **Verify** with the fake-model test below.

### Forcing tool calls (opt-in)
- `inquisitor.harness.verdict.tool-choice=auto|required`, default `auto`, only
  meaningful in `tool` mode.
- `required` sends `tool_choice: "required"` through `OpenAiChatOptions.toolChoice`
  (present in Spring AI 2.0). The model must call *some* tool every turn, so plain
  text is impossible and finishing means calling `submitVerdict`. llama.cpp
  enforces it with a grammar, which also enforces the `outcome` enum.
- **Mixed turns:** the model may call `submitVerdict` in the same turn as a real
  tool. Spring AI's `returnDirect` applies only when *every* call in the turn is
  `returnDirect`, so the real tool runs, the loop continues, and the holder is
  already filled. Choose one of:
  - (a) Set `parallelToolCalls=false` in `tool` mode, so each turn holds one call.
    Simplest.
  - (b) Treat a filled holder as final and stop at the next model turn.
  - Recommendation: (a), and check that llama.cpp honours it.

### System prompt
`HarnessSystemPrompt` gets a `tool`-mode variant. Step 3 becomes "when you have
verified every expectation, call `submitVerdict` — never answer in plain text", and
the evidence rule refers to the tool's `evidence` parameter. The text for
`structured-output` mode is unchanged.

## Steps

1. **Verdict tool and holder:** `SubmitVerdictTool` (its `@Tool` method returns a
   short acknowledgement) and the `ToolContext` holder key.
2. **`LlmStepRunner` tool mode:** per-step tool registration, reading the holder,
   the fallback, and closing the memory entry.
3. **Properties and starter wiring:** `inquisitor.harness.verdict.mode` and
   `tool-choice`; `parallelToolCalls=false` and `toolChoice` set per request in
   `tool` mode.
4. **System-prompt variant.**
5. **Tests** (fake `ChatModel`, as in `laterStepsSeeEarlierStepsToolCallsAndResponses`):
   - http call, then `submitVerdict(PASS)` → PASS verdict, with the ledger holding
     only the http call;
   - `submitVerdict(FAIL)` → FAIL, so the scenario fails fast;
   - the model ends with text JSON → today's parsing still works;
   - the model ends with text that is not a verdict → synthetic FAIL;
   - the next step's request contains a tool response for the previous step's
     `submitVerdict` call, so no dangling call;
   - `tool-choice=required` and `parallelToolCalls=false` reach the request options;
   - the evaluation starter does not record or judge `submitVerdict`.
6. **Commit the analysis script** as `scripts/analyze-actor-traffic.py`. It reads
   the llmctl `*.debug.jsonl` logs for a time window and prints zero-call steps,
   repeated calls, reasoning/output mismatches, argument naming, tokens and model
   time. Add a short usage note. It depends on llmctl's log format.
7. **Measure** (below), then decide on the default.
8. **Docs:** README section, a `docs/decisions.md` entry, and the CLAUDE.md source
   layout note.

## Measurement

Same setup as the baseline: `ExplicitScenarioSuiteTest`, Qwen3.8-27B actor
(temperature 0.8, top-k 20, top-p 0.95, min-p 0, neutral penalties, 16k context),
Bolt-74B judge with thinking **off**, llmctl debug logging on. Run each
configuration twice and analyse the actor traffic with the analysis script. The
temperature-0.8 baseline ran with the judge's thinking accidentally on, so compare
judge labels only between the two `tool` configurations and use actor metrics for
the comparison with the baseline.

| Configuration | Runs |
|---|---|
| Baseline: `structured-output`, temperature 0.8 (done 2026-12-02 on `480621a`): repeated calls 5 and 3 + one 68-turn loop; 1 and 2 failed tests, all caused by duplicate writes or the loop | 2 |
| `tool` + `tool-choice=auto` | 2 |
| `tool` + `tool-choice=required` | 2 |

Metrics:
- repeated tool calls, split into reads and writes;
- verdicts without an outcome, and other synthetic FAILs;
- zero-call steps, which must stay at 0;
- steps ended without `submitVerdict`;
- the judge's contradicted count;
- failed tests;
- tokens and model time.

Then run `FaultDetectionTests` / `FaultDetectionSuiteTest` in the best
configuration to confirm that bug detection doesn't regress.

### Results (2026-12-02)

Actor Qwen3.8-27B (temp 0.8), judge Bolt-74B (thinking off), `ExplicitScenarioSuiteTest`,
two runs per configuration, run with `--no-configuration-cache` (the configuration cache
freezes the test JVM's environment, which silently kept the first attempt in
structured-output mode).

| | Baseline `structured-output` | `tool` + `auto` | `tool` + `required` |
|---|---|---|---|
| Repeated tool calls (writes), per run | 5 (2) / 3 (2) + a 68-turn loop | 0 / 0 | 0 / 0 |
| Steps without a proper verdict | 0 / 1 | 0 / 0 | 0 / 0 |
| Zero-call steps (incl. verdict-only first reply) | 0 / 0 | 0 / 0 | 0 / 0 |
| Plain-text replies | n/a | 0 of 188 turns | 0 of 188 turns |
| Several verdicts in a step | n/a | 0 | 0 |
| Failed tests (all caused by the actor) | 1 / 2 | 0 / 0 | 0 / 0 |
| Judge: grounded | n/a (judge thinking on) | 38/38, 38/38 | 38/38, 38/38 |
| Model time per run | 802 s / 1,027 s | 545 s / 529 s | 551 s / 551 s |

`tool` mode removed the copy-the-previous-reply failure in all four runs; `required`
adds nothing over `auto` on this model and costs nothing either.

### Fault detection (2026-12-02)

`FaultDetectionSuiteTest` (fails anywhere) and `FaultDetectionTests` (fails at the
exact step), each with the three seeded bugs, two runs per mode (`tool` with
`tool-choice=auto`). All 8 jobs passed (12/12 bug detections per mode), but the
quality of the detections differs:

| | `structured-output` | `tool` + `auto` |
|---|---|---|
| Bugs caught by a real FAIL verdict | 11 of 12 | **12 of 12** |
| Bugs "caught" by a synthetic FAIL | 1 (`WRONG_CURRENCY`: the actor said "Verdict: FAIL" but re-sent the same SQL query 72 times until the 16k context filled) | 0 |
| Repeated tool calls | 75 (incl. 2 duplicate transfers; one detection rested on a balance distorted by its own duplicate) | 1 (a read) |
| Actor model calls (4 jobs) | 160 | 80 |

Tool mode does not weaken bug detection; it removes detections that only happened
through a loop or a corrupted state.

Side finding: the structured-output JSON schema sent to the model lists only
`evidence` and `reasoning` as required. `outcome` is optional because
`StepVerdict.outcome` is `@Nullable` (#26), which likely explains the earlier
verdicts without an outcome. Fix separately.

**Success:** repeated writes and missing outcomes drop to (nearly) 0 in at least one
`tool` configuration, with no regression in zero-call steps, fault detection or
model time. Only then consider making `tool` the default, in a separate change.

## Decisions (review, 2026-12-02)

1. **Default:** keep `structured-output` as the default in this task; switch only
   after measuring, in a separate change.
2. **Several `submitVerdict` calls in one step:** the last one wins.
3. **Analysis script:** commit it under `scripts/` (step 6).
4. **Judge verdict tool:** not yet; out of scope.
5. **Runaway tool loops:** handled by a per-step model-call limit,
   [task 17](task-17-step-loop-limit.md), independent of the verdict mode.
