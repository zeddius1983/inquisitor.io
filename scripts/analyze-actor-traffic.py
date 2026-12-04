#!/usr/bin/env python3
"""Measure the actor model's behaviour in one evaluate run from llmctl debug logs.

llmctl's relay records every chat/completions request and reply to
~/.local/state/llmctl/logs/session-*.debug.jsonl when its debug session is enabled.
This script reads them for a time window (one evaluate run), keeps the actor's calls
(by model name), groups them into scenario steps (a step starts at a request whose
last message is a user message) and reports:

  - zero-call steps:      the step's first reply has no real tool call (plain text,
                          or in verdict-tool mode only the submitVerdict call)
  - repeated tool calls:  a tool call identical to the one just answered (reads/writes)
  - intent mismatches:    the reasoning says it will call a tool, the reply has none
  - argument naming:      real parameter names vs arg0..argN
  - malformed arguments:  tool-call arguments that are not a JSON object
  - missing arguments:    tool calls without an argument their tool's schema requires
  - tool errors:          tool results starting with "Tool error" (the tool rejected the
                          call), and whether a later call in the step (any tool) succeeded
  - verdict tool (tool mode only): steps ended without submitVerdict, steps with
    several verdict calls, steps whose last reply is plain text
  - prompt/completion tokens and model time

Usage:
  start=$(date +%s%3N); ./gradlew :inquisitor-demo:evaluate ...; end=$(date +%s%3N)
  python3 -I scripts/analyze-actor-traffic.py "$start" "$end" [model-substring] [logs-dir]

model-substring defaults to "Qwen"; logs-dir to ~/.local/state/llmctl/logs.
Tied to llmctl's log format: request records carry `body` (the request JSON), reply
records carry `reply` with `reasoning`, `content`, `tool_calls`, `finish` and token counts.
"""
import glob
import json
import os
import re
import sys
from collections import Counter

start_ms, end_ms = int(sys.argv[1]), int(sys.argv[2])
model_sub = sys.argv[3] if len(sys.argv) > 3 else "Qwen"
logs = sys.argv[4] if len(sys.argv) > 4 else os.path.expanduser("~/.local/state/llmctl/logs")

INTENT = re.compile(r"\b(need(s)? (to )?call|let'?s do|i'?ll call|let me call|i will call|"
                    r"call the (http|sql)|need to (send|issue|make|run|query|fetch|post|get))", re.I)
WRITE = re.compile(r'"(POST|PUT|PATCH|DELETE)"')
VERDICT_TOOL = "submitVerdict"

pairs = {}
for path in glob.glob(os.path.join(logs, "session-*.debug.jsonl")):
    with open(path) as f:
        for line in f:
            try:
                r = json.loads(line)
            except json.JSONDecodeError:
                continue
            key = (path, r.get("id"))
            pairs.setdefault(key, {})[r["kind"]] = r

calls = []
for (path, rid), p in pairs.items():
    req, rep = p.get("request"), p.get("reply")
    if not req or not rep:
        continue
    if not (start_ms <= req.get("at_ms", 0) <= end_ms):
        continue
    if model_sub not in (req["body"].get("model") or ""):
        continue
    calls.append((req["at_ms"], req, rep))
calls.sort(key=lambda c: c[0])

steps, current = [], None
for at, req, rep in calls:
    msgs = req["body"]["messages"]
    if msgs[-1]["role"] == "user":
        current = {"title": msgs[-1]["content"], "turns": []}
        steps.append(current)
    if current is not None:
        current["turns"].append((req, rep))


def step_title(text):
    m = re.search(r"^Step \d+: (.*)$", text, re.M)
    return (m.group(1) if m else text.splitlines()[0])[:70]


def tcs(rep):
    return (rep.get("reply") or {}).get("tool_calls") or []


zero_call, repeats, mismatches, malformed = [], [], [], []
missing_args, tool_errors = [], []
no_verdict, several_verdicts, text_endings = [], [], []
verdict_mode_steps = 0
arg_names = Counter()
prompt_tok = compl_tok = elapsed = 0
tool_turns = 0
for s in steps:
    first_rep = s["turns"][0][1]
    first_names = [c["name"] for c in tcs(first_rep)]
    # A first reply with no real tool call: plain text, or (verdict-tool mode) only the verdict.
    if not first_names or set(first_names) == {VERDICT_TOOL}:
        zero_call.append(step_title(s["title"]))
    offered = [t["function"]["name"] for t in s["turns"][0][0]["body"].get("tools") or []]
    if VERDICT_TOOL in offered:
        verdict_mode_steps += 1
        verdicts = sum(c["name"] == VERDICT_TOOL for _, rep in s["turns"] for c in tcs(rep))
        if verdicts == 0:
            no_verdict.append(step_title(s["title"]))
        elif verdicts > 1:
            several_verdicts.append((step_title(s["title"]), verdicts))
        if not tcs(s["turns"][-1][1]):
            text_endings.append(step_title(s["title"]))
    required = {t["function"]["name"]: set((t["function"].get("parameters") or {}).get("required") or [])
                for t in s["turns"][0][0]["body"].get("tools") or []}
    pending_errors = {}
    for req, rep in s["turns"]:
        msgs = req["body"]["messages"]
        # The tool results this request adds: the tool messages after the last assistant message.
        last_assistant = max((i for i, m in enumerate(msgs) if m["role"] == "assistant"), default=-1)
        answered = {}
        if last_assistant >= 0:
            for c in msgs[last_assistant].get("tool_calls") or []:
                answered[c["id"]] = c["function"]["name"]
        # Results of one batch of calls: a success only recovers an error the model had
        # already seen and retried after (state "retried"), never a sibling in the same
        # batch. New errors are added after, so this batch's successes can't recover them.
        new_errors, batch_succeeded = [], False
        for m in msgs[last_assistant + 1:]:
            if m["role"] != "tool":
                continue
            content = m.get("content") if isinstance(m.get("content"), str) else json.dumps(m.get("content"))
            text = content.lstrip('"')
            tool = answered.get(m.get("tool_call_id"), "?")
            if text.startswith("Tool error"):
                new_errors.append([step_title(s["title"]), tool, text[:100], "not retried"])
            elif tool != VERDICT_TOOL:
                batch_succeeded = True
        if batch_succeeded:
            # A successful call with any tool counts: the model may switch tools to
            # recover (e.g. sqlQuery after sqlScript rejected a statement).
            for key in [k for k, error in pending_errors.items() if error[3] == "retried"]:
                pending_errors.pop(key)[3] = "recovered"
        for error in new_errors:
            tool_errors.append(error)
            pending_errors[len(tool_errors)] = error
        for c in tcs(rep):
            try:
                a = json.loads(c["arguments"])
            except (ValueError, TypeError):
                continue
            if isinstance(a, dict):
                absent = sorted(k for k in required.get(c["name"], ()) if a.get(k) in (None, ""))
                if absent:
                    missing_args.append((step_title(s["title"]), c["name"], absent))
            if c["name"] != VERDICT_TOOL:
                for error in pending_errors.values():
                    if error[3] == "not retried":
                        error[3] = "retried"
        body = rep.get("reply") or {}
        prompt_tok += body.get("prompt_tokens") or 0
        compl_tok += body.get("completion_tokens") or 0
        elapsed += rep.get("elapsed_ms") or 0
        calls_now = tcs(rep)
        reasoning = body.get("reasoning") or ""
        if calls_now:
            tool_turns += 1
            for c in calls_now:
                try:
                    a = json.loads(c["arguments"])
                    if not isinstance(a, dict):
                        raise ValueError
                    for k in a:
                        arg_names["argN" if re.fullmatch(r"arg\d+", k) else "named"] += 1
                except (ValueError, TypeError):
                    malformed.append((step_title(s["title"]), c["arguments"][:80]))
            msgs = req["body"]["messages"]
            prev = [m for m in msgs if m["role"] == "assistant" and m.get("tool_calls")]
            if msgs[-1]["role"] == "tool" and prev:
                before = [(c["function"]["name"], c["function"]["arguments"]) for c in prev[-1]["tool_calls"]]
                now = [(c["name"], c["arguments"]) for c in calls_now]
                if before == now:
                    kind = "write" if any(WRITE.search(a) for _, a in now) else "read"
                    repeats.append((step_title(s["title"]), kind, reasoning[:110].replace("\n", " ")))
        elif INTENT.search(reasoning):
            mismatches.append((step_title(s["title"]), reasoning[:110].replace("\n", " ")))

print(f"model calls: {len(calls)}   steps: {len(steps)}   turns ending in tool calls: {tool_turns}")
print(f"tokens: prompt {prompt_tok:,}  completion {compl_tok:,}   model time: {elapsed / 1000:.0f} s")
print(f"tool-argument names: {dict(arg_names)}")
print(f"\nzero-call steps ({len(zero_call)}):")
for t in zero_call:
    print("  -", t)
print(f"\nrepeated tool calls ({len(repeats)}):")
for t, kind, r in repeats:
    print(f"  - [{kind}] {t}\n      reasoning: {r}")
print(f"\nreasoning says 'call a tool', reply has none ({len(mismatches)}):")
for t, r in mismatches:
    print(f"  - {t}\n      reasoning: {r}")
if verdict_mode_steps:
    print(f"\nverdict tool offered in {verdict_mode_steps} of {len(steps)} steps")
    print(f"  steps ended without {VERDICT_TOOL} ({len(no_verdict)}): {no_verdict}")
    print(f"  steps with several {VERDICT_TOOL} calls ({len(several_verdicts)}): {several_verdicts}")
    print(f"  steps whose last reply is plain text ({len(text_endings)}): {text_endings}")
else:
    print("\nverdict tool: not offered (structured-output mode)")
print(f"\nmalformed tool arguments ({len(malformed)}):")
for t, a in malformed:
    print(f"  - {t}: {a}")
print(f"\ntool calls missing a required argument ({len(missing_args)}):")
for t, name, absent in missing_args:
    print(f"  - {t}: {name} without {absent}")
print(f"\ntool errors ({len(tool_errors)}; recovered {sum(e[3] == 'recovered' for e in tool_errors)}):")
for t, name, text, state in tool_errors:
    print(f"  - [{state}] {t}: {name}: {text}")
