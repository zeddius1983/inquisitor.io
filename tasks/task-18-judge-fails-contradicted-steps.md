# Task 18 — Let the judge fail a contradicted PASS (opt-in)

> Status: **✅ implemented and measured (2026-12-03).** Independent of
> [task 16](task-16-verdict-tool.md) and [task 17](task-17-step-loop-limit.md).

## Why

The evaluation judge only scores. `EvaluationStepRunner` returns the actor's
`StepRun` unchanged; `docs/decisions.md` calls this "decorator transparency is the
contract". So a verdict the judge has shown to be false still passes the test.

The Nemotron fault-detection runs (2026-12-03, `structured-output` mode) show the cost:
- `TRANSFER_CREDIT_DROPPED` was missed twice. "Verify resulting balances" made no tool
  call and passed on invented `GET /accounts/…` responses (Carol at 1250 where the bug
  leaves 1000, with a made-up `createdAt`).
- The judge (Qwen3.8-27B) classified that step **CONTRADICTED, score 0.000**: the
  trace had no GET calls at all. The test stayed green.

Tool mode (task 16) removes most of this at the source, but a consumer can't assume
every actor model behaves. When a separate judge model has already proved a PASS false,
the user should be able to choose that the test fails.

This keeps scenario execution LLM-only: no harness rule about which tools a step needs.
It is a second model's ruling on the actor's claim, and it applies only when the user
turns it on.

## Design

### Property
- `inquisitor.harness.evaluation.fail-on`, an enum `EvaluationFailOn`:
  - `none` (**default**): today's behaviour, the judge only observes;
  - `contradicted`: a PASS the judge classifies CONTRADICTED fails the step.
- The value is a **threshold**: it names the least severe category that still fails a
  step. A later `unsupported` would mean UNSUPPORTED or CONTRADICTED, and can be added
  without breaking anyone. `unsupported` and `partially-grounded` were added after review (decision 4).
- It goes in `EvaluationProperties` as a new component (`@DefaultValue("none")`,
  null → `NONE`). A source-compatible constructor keeps the old 4-argument shape, as
  for the harness properties.
- It only matters when `inquisitor.harness.evaluation.enabled=true`.
- **Property only:** no `evaluate` task option in the Gradle plugin. Set it in
  `application.yml` (or a test profile). Setting it through an environment variable
  runs into the configuration-cache pitfall from task 16, so the README example uses
  YAML.

### What gets overruled
Only one combination fails a step:

| Actor verdict | Judge category | With `fail-on: contradicted` |
|---|---|---|
| PASS | CONTRADICTED | **the step becomes FAIL** |
| PASS | GROUNDED / PARTIALLY_GROUNDED / UNSUPPORTED | unchanged |
| FAIL | any | unchanged: the judge never turns a FAIL into a PASS |
| synthetic (harness-made) | not evaluated | unchanged |
| any | judge error, or no category returned | unchanged: judge failures still never fail a step |

- **Why only CONTRADICTED:** it is the one category that means "the trace disproves
  the claim, or a claimed action never happened". UNSUPPORTED and PARTIALLY_GROUNDED
  are judgment calls where a weaker judge model disagrees more often. See open question 1.
- **Why never FAIL → PASS:** a false FAIL is noisy but safe; flipping it to PASS would
  let the judge hide a real bug.

### Overruled run
- `EvaluationStepRunner` returns a new `StepRun`:
  - verdict `FAIL`;
  - reasoning: "The evaluation judge contradicted the actor's PASS: <findings>";
  - evidence: the actor's evidence followed by the judge's findings;
  - the same tool calls and elapsed time.
- It is **not** marked `synthetic`. That flag means "no actor claim to audit", and
  here there was one.
- `ScenarioExecutor`'s fail-fast handles the rest: the scenario stops, and the JUnit
  sub-test fails with the reasoning above, so the cause is visible in the test output.
- Chat memory still holds the actor's PASS. That is harmless, because a FAIL ends the
  scenario and no later step reads that conversation.

### Reporting and logging
- New `EvaluationStepRunnerCallback` default method:
  `verdictOverruled(StepRequest request, StepRun actorRun, StepRun overruledRun, EvaluationResponse response)`.
  It is called after `evaluationCompleted` and forwarded in `andThen`.
  It is a default method, so existing callback implementations still compile.
- `StepEvaluationRecorder` marks the record as overruled. `StepEvaluationRecord` gets
  a boolean `overruled`, with a compatible constructor.
- The report shows the actor's original outcome, the judge's category and an
  "overruled by the judge" marker. HTML, Markdown and JSON renderers all show it.
  The report's expectation-aware PASSED/FAILED reads the overruled outcome, since that
  is what JUnit saw.
- Plain and Markdown evaluation loggers narrate it, e.g.
  "> **Overruled — step 4/4:** the judge contradicted the actor's PASS; the step fails."

### Fault-detection runs
With `fail-on: contradicted`, a missed bug can still fail its `expect = FAIL` scenario, through
the judge rather than the actor. That is correct for a consumer, but it blurs oracle
calibration:
- `FaultDetectionTests` runs with evaluation off, so it is unaffected.
- The demo keeps `fail-on: none` (the default), so `FaultDetectionSuiteTest` keeps
  measuring the actor alone.
- The report's overruled marker shows which detections came from the judge.

## Steps

1. `EvaluationFailOn` enum (`NONE`, `CONTRADICTED`) with a method deciding whether a
   category fails; `EvaluationProperties.failOn` plus the compatible constructor;
   README YAML example.
2. `EvaluationStepRunner`:
   - an `EvaluationFailOn` passed as a new constructor argument;
   - the existing 3-argument constructor stays and defaults to `NONE`;
   - build the overruled `StepRun` and fire `verdictOverruled`.
3. The `verdictOverruled` callback, and its forwarding in `andThen`.
4. `StepEvaluationRecord.overruled`, the recorder, and the three report renderers.
5. Plain and Markdown evaluation loggers.
6. Starter wiring: pass the property into `EvaluationStepRunner`.
7. Tests, with a fake actor `StepRunner` and a stub `Evaluator`:
   - PASS + CONTRADICTED, `fail-on: contradicted` → FAIL with the judge's findings,
     not synthetic, callback fired;
   - the same with `fail-on: none` → unchanged (today's contract);
   - PASS + UNSUPPORTED / PARTIALLY_GROUNDED / GROUNDED → unchanged;
   - FAIL + CONTRADICTED → unchanged;
   - a synthetic run → not evaluated, unchanged;
   - the judge throws, or returns no category → unchanged;
   - the property default (`none`), binding of `contradicted`, and rejection of an
     unknown value;
   - the report shows the overruled marker; the JSON contains `overruled: true`;
   - the scenario stops at the overruled step (fail-fast).
8. Docs:
   - a `docs/decisions.md` entry: transparency stays the default, and enforcement is
     opt-in and limited to PASS + CONTRADICTED;
   - the README evaluation section;
   - the CLAUDE.md module-map line.

## Measurement

Same setup as the Nemotron series: Nemotron actor, Qwen3.8-27B judge,
`fail-on: contradicted`.
1. **False overrules:** `ExplicitScenarioSuiteTest` in `tool` mode, two runs. The
   actor is grounded 38/38 there, so any overrule is a judge false positive. Expect 0.
2. **Caught fabrications:** `ExplicitScenarioSuiteTest` and `FaultDetectionSuiteTest`
   in `structured-output` mode, two runs each. The zero-call steps the judge
   contradicts should now fail. Compare against the 2026-12-03 runs (10 skipped steps
   in a green build; `TRANSFER_CREDIT_DROPPED` missed twice).

### Results (2026-12-03)

Nemotron-3.5-Bolt-74B-A9B actor, Qwen3.8-27B judge, `fail-on: contradicted`, set through
the environment with `--no-configuration-cache`.

| Run | Outcome | Judge | Overrules |
|---|---|---|---|
| Explicit, `tool`, run 1 | green | 38/38 grounded | 0 |
| Explicit, `tool`, run 2 | green | 38/38 grounded | 0 |
| Fault detection, `structured-output`, run 1 | all bugs caught | 6/6 grounded | 0 |
| Fault detection, `structured-output`, run 2 | all bugs caught | 7/7 grounded | 0 |
| Explicit, `structured-output`, run 1 | 5 failed | 25 grounded, 3 contradicted, 1 unsupported | 3 |
| Explicit, `structured-output`, run 2 | 4 failed | 25 grounded, 4 contradicted | 4 |

- **No false overrules.** Not one step the actor really verified was overruled; the
  judge rated every such step GROUNDED.
- **Every fabricated PASS failed.** In the structured explicit runs, 7 steps passed
  without making a single tool call, and the judge contradicted and overruled all 7.
  Before this change, these were green tests (compare structured run 2 of the morning
  series: 10 skipped steps, build green).
- **The other failures are not overrules.** Run 1's two remaining failures were an
  actor FAIL with no tool call (judged UNSUPPORTED; a FAIL is never overruled) and a
  synthetic FAIL from an empty reply.
- The fault-detection runs gave the option nothing to do: this time the actor made the
  calls, so it didn't re-test the morning's missed `TRANSFER_CREDIT_DROPPED`.
- `unsupported` and `partially-grounded` were not measured: the judge produced only one
  UNSUPPORTED rating, on an actor FAIL, and no UNSUPPORTED or PARTIALLY_GROUNDED rating on a PASS in these runs.
- The first `tool` run's numbers are from notes; its log was lost in a machine reboot.

## Acceptance

- With `fail-on: none` (the default), nothing changes, and the existing evaluation
  tests pass unchanged.
- With `fail-on: contradicted`, a PASS the judge classifies CONTRADICTED fails the step and the
  scenario, with the judge's findings in the failure message and an overruled marker
  in the report.
- No other combination changes a verdict.
- `./gradlew build` passes.

## Decisions (review, 2026-12-03)

1. **Naming:** an enum, `fail-on: none | contradicted`, read as a threshold, so
   stricter levels can be added later without breaking anyone.
2. **Switch:** property only; no Gradle `evaluate` task option.
3. **Second judge opinion before overruling:** not yet. Revisit if the measurement
   shows false overrules.
4. **Stricter levels (follow-up, 2026-12-03):** `unsupported` and `partially-grounded`
   ship too, with the same threshold reading: `unsupported` fails UNSUPPORTED or
   CONTRADICTED, `partially-grounded` fails anything but GROUNDED. `contradicted` stays
   the recommended level in the docs.
