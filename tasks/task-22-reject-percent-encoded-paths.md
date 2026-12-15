# Task 22 — Reject percent-encoded paths in httpRequest

> Status: **📝 proposed — undecided, for review.** Builds on
> [task 20](task-20-tool-argument-validation.md) (tool errors).

## Why

`httpRequest` takes raw, unencoded paths and URL-encodes them itself. Both its parameter
description and the harness system prompt say so: "Never percent-encode values yourself
(no %20): it would be encoded twice." Weak models do it anyway.

With Qwen3.5-4B as the actor (2026-12-04, explicit suite, 8 runs), "Confirm every account
exists" sent `GET /accounts?owner=Jackie%20C` in **every run**. The tool turned it into
`Jackie%2520C`, which matches no owner, so the app correctly returned nothing. Then:
- **7 runs:** the model retried with `?owner=Jackie C`, found the account and passed. But
  the judge rated the correct PASS CONTRADICTED in 4 of them, because of the failed first
  lookup. Task 20 now tells the judge about retries and about the encoding rule.
- **1 run:** the model encoded all three owners, didn't retry, saw the accounts in an
  unfiltered list, and **failed the step**, blaming the app's owner filter. The app was
  fine, and the judge rated that FAIL GROUNDED.

The tool knows this mistake when it sees it. It can return a tool error the model can act
on, instead of sending a request that can't match and leaving the model to draw the wrong
conclusion.

## Design

### Detection
- A path contains a percent escape: `%` followed by two hex digits (`%20`, `%2F`,
  `%C3%A9`). The check covers the query string and the path segments.
- A `%` that isn't followed by two hex digits (`?discount=50%`) is not an escape and is
  sent as today; the tool encodes it.

### Result
A tool error, nothing sent:
```text
Tool error: the path contains percent-encoding (%20). The request was not sent. Call
httpRequest again with the path written raw, e.g. /accounts?owner=Jackie C; the tool
encodes it.
```
The example is the model's own path, decoded, so the fix is concrete. If decoding fails
(an invalid UTF-8 sequence), the message gives the generic advice without an example.

### The trade-off: literal escape sequences
A scenario might need a literal `%XX` in a value, for example to test that the app
handles a name containing `%41` as text. With this check that request can't be sent.
Options:
- **(a) Always reject** (simplest). The rare scenario that needs it can't use
  `httpRequest`; it would need a custom tool.
- **(b) Reject, with an opt-out argument** on the tool, e.g. `encoded: true` meaning
  "send the path as given, it is already encoded". It's an extra parameter the model
  might misuse to get past the check, which defeats the point with exactly the weak
  models this is for.
- **(c) Reject, with an opt-out property**: `inquisitor.harness.http.allow-encoded-paths`
  (default `false`). A consumer whose scenarios need literal escapes turns it on for the
  whole suite. Configuration, not model choice.
- **(d) Decode instead of rejecting**: silently turn `%20` into a space before encoding.
  It fixes the common case without a retry, but the harness guesses what the model
  meant, which task 20 decided against (decision 2), and it changes a literal `%41`
  without telling anyone.

Recommendation: **(c)**. The common case gets a tool error and a retry; the rare
scenario has a documented switch; the model can't bypass it.

### What doesn't change
- Request bodies and headers are not checked; only `path`.
- An app's own percent-encoded values in responses are untouched.

## Steps

1. `HttpRequestTool`: the check in `validate` (after the leading-`/` check), the decoded
   example, and the property switch.
2. `InquisitorHarnessProperties`: `http.allow-encoded-paths` (if option (c)), with a
   compatible constructor, as for earlier properties.
3. Tests:
   - `%20`, `%2F` and a multi-byte `%C3%A9` are rejected with the decoded example;
   - `50%` and `%zz` are not escapes and are sent;
   - an invalid UTF-8 escape gives the generic advice;
   - with the property on, an encoded path is sent as given;
   - the scripted-model starter test: an encoded path, the tool error, a raw retry, PASS.
4. Docs: README "Tool errors and retries", `docs/decisions.md`.

## Measurement

Qwen3.5-4B actor, Nemotron judge, `ExplicitScenarioSuiteTest`, three runs:
- the `%20` lookup becomes a tool error followed by a raw retry, in every run;
- no false FAIL on "Confirm every account exists";
- the analysis script reports the tool errors as recovered.

## Open questions (for review)

1. **Do it at all?** The judge-side fixes (task 20's prompt sentence, task 21) already
   stop the false CONTRADICTED; this mainly prevents the actor's false FAIL.
2. **Literal escapes:** (a) always reject, (b) a tool argument, (c) a property
   (recommended), or (d) decode silently?
3. **Release:** with 0.8.1 (task 20's PR), or later?
