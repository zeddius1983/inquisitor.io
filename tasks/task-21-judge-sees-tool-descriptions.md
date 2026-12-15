# Task 21 — Give the judge the actor's tool descriptions

> Status: **📝 proposed — for review before implementation.** Follows
> [task 20](task-20-tool-argument-validation.md).

## Why

The evaluation judge audits a step's verdict against the tool trace, but it never sees
what the tools are or how their arguments work. It only sees calls like
`#0 httpRequest({"method":"GET","path":"/accounts?owner=Jackie%20C"}) -> ...`.

With Qwen3.5-4B as the actor (2026-12-04), "Confirm every account exists" first looked up
`?owner=Jackie%20C`, which found nothing because `httpRequest` encodes the path itself,
so the space was encoded twice. It then retried with `?owner=Jackie C` and found the
account. In the 6 runs where the actor did that and passed, the Nemotron judge ruled
the correct PASS CONTRADICTED 4 times:
- at first because of the failed first lookup;
- then, after task 20 told the judge that a corrected attempt is not a contradiction,
  because it took `%20` for the correct form and the raw retry for "a different request
  than the step instruction specifies".

In a seventh run the actor percent-encoded all three owners, didn't retry, concluded the
app's owner filter was broken and failed the step. The app was fine, but the judge rated
that FAIL GROUNDED, since it couldn't tell the actor's own encoding caused the empty
results.

Task 20 fixed this case with one sentence in the judge prompt, stating the
`httpRequest` encoding rule. That puts knowledge of one built-in tool into the evaluation
module, and it doesn't help with other tools:
- `sqlQuery` vs `sqlScript` (the judge can't tell a script name from a statement);
- **custom tools** ([task 19](task-19-custom-tool-demo.md)), whose conventions the
  evaluation module can't know at all;
- MCP tools from a `ToolCallbackProvider`.

Under `fail-on: contradicted`, every such misreading fails a correct step.

## Design

### What the judge gets
A **TOOLS** section in the judge prompt, before the trace: for each tool that **appears
in the step's trace**, its name, its description and its parameters' descriptions, as
the actor model saw them. Tools the step didn't call are left out, to keep the prompt
short.

Example:
```text
TOOLS (as the agent saw them):
- httpRequest: Make an HTTP request to a target application ...
    method: HTTP method: GET, POST, PUT, PATCH or DELETE
    path: request path with optional query string, written raw and unencoded — the
          tool URL-encodes it ...
```

The task-20 sentence about `httpRequest` is then removed: the tool's own description
says the same thing, so the judge prompt is generic again.

The `submitVerdict` tool is never listed; it isn't in the trace.

### Where the descriptions come from
`RecordingToolCallback` already wraps every tool whose calls reach the trace, and it has
the `ToolDefinition` (name, description, JSON input schema). Options:

- **(a) Record the definition with each call.** Add the description and schema to
  `ToolCallRecord`. Simple and exact, since it's what the actor was offered. But
  `ToolCallRecord` is public API in the core (`inquisitor-harness`), so it needs a
  compatible constructor, and every record repeats the same text.
- **(b) A tool catalog in the evaluation module.** `RecordingToolCallback` registers its
  definition in a shared `ToolCatalog` (name → definition) when it's created, and
  `EvaluationStepRunner` looks up the tools named in the trace. No core API change. Tools
  that share a name (two MCP servers) would need a rule (first wins, or both listed).
- **(c) Pass the definitions through the ledger.** The runner's per-step ledger carries
  the definitions next to the records. Exact per step, but it changes the ledger type
  in `TraceKeys`, which the core and evaluation module share.

Recommendation: **(b)**. It stays inside the evaluation module, which already owns the
recording wrapper, and the judge only needs the definitions of tools that were recorded.

### Rendering
- Description and parameter descriptions are taken from the JSON schema
  (`properties.*.description`), with `required` marked.
- Each description is cut at a fixed length (e.g. 600 characters) so a verbose MCP tool
  can't flood the judge's context. The judge runs with a 16k context in the demo setup.

### Prompt
Under the retry paragraph from task 20:
> TOOLS lists each tool the agent called, as the agent saw it. Judge the agent's
> arguments by these definitions, not by how the step text writes them.

## Steps

1. `ToolCatalog` in `inquisitor-harness-evaluation`, filled by `RecordingToolCallback`
   (the evaluation starter shares one instance between the decorator, the
   `BeanPostProcessor` and the runner).
2. `EvaluationStepRunner` renders the TOOLS section for the tools in the trace and
   passes it to `StepEvaluator`; `StepEvaluator.PROMPT` gets a `<<tools>>` placeholder
   and the paragraph above. Remove the task-20 `httpRequest` sentence.
3. Tests:
   - only tools present in the trace are listed, in first-call order;
   - parameter descriptions and `required` are rendered from the schema;
   - long descriptions are cut;
   - a step with no tool calls has no TOOLS section;
   - a provider (MCP-like) tool and a custom `ToolCallback` bean are both described;
   - the prompt no longer names `httpRequest`.
4. Docs: README evaluation section, `docs/decisions.md` (replaces the task-20 special
   case), CLAUDE.md if the evaluation module line changes.

## Measurement

Qwen3.5-4B actor, Nemotron judge, `ExplicitScenarioSuiteTest`, three runs:
- the `Jackie%20C` retry step must be GROUNDED every time, as with the task-20 sentence;
- no change elsewhere (37–38 GROUNDED per run);
- judge prompt size and judge time per step, before and after.

If a custom tool exists by then (task 19), one run of its scenario as well.

## Acceptance

- The judge sees the description of every tool in the step's trace, custom and MCP
  tools included, and nothing about tools the step didn't use.
- The judge prompt has no tool-specific text.
- The `Jackie%20C` retry step is rated GROUNDED.
- `./gradlew build` passes.

## Open questions (for review)

1. **Source of the descriptions:** (a) on each `ToolCallRecord`, (b) a `ToolCatalog` in
   the evaluation module (recommended), or (c) through the ledger?
2. **Description length cap:** 600 characters per tool, or no cap?
3. **Show the report?** Should the HTML report's step page also list the tool
   descriptions the judge saw, or only the trace as today?
