"""Classify the public original download/reopen Android instrumentation run."""

import argparse
import json
from pathlib import Path
import re


REOPENED = "AST_SIM: ADAPTIVE_PUBLIC_ORIGINAL_REOPENED_OK"
EXTERNAL = re.compile(r"AST_SIM: ADAPTIVE_PUBLIC_ORIGINAL_EXTERNAL_HTTP_(401|403|429|502|503|504)")


def evaluate(transcript, command_exit):
    lines = [line.strip() for line in transcript.splitlines()]
    result = {"scope": "public_original_emulator", "state": "failed", "command_exit": command_exit}
    if command_exit:
        return {**result, "reason": "instrumentation command did not finish successfully"}
    if any(line.startswith(("AST_SIM: FAIL", "INSTRUMENTATION_FAILED:",
                            "INSTRUMENTATION_RESULT: error=", "INSTRUMENTATION_ABORTED:"))
           or "Process crashed." in line for line in lines):
        return {**result, "reason": "instrumentation reported a failure"}
    if [line for line in lines if line.startswith("INSTRUMENTATION_CODE:")] != ["INSTRUMENTATION_CODE: 0"]:
        return {**result, "reason": "missing or nonzero instrumentation completion code"}
    results = [line for line in lines if line.startswith("INSTRUMENTATION_RESULT: result=")]
    blocked = [match[1] for line in lines if (match := EXTERNAL.fullmatch(line))]
    reopen_count = lines.count(REOPENED)
    if results == ["INSTRUMENTATION_RESULT: result=LIVE_ADAPTIVE_PASS"] and reopen_count == 1 and not blocked:
        return {**result, "state": "passed"}
    if results == ["INSTRUMENTATION_RESULT: result=LIVE_ADAPTIVE_EXTERNAL_BLOCK"] and not reopen_count and len(blocked) == 1:
        return {**result, "state": "external_block", "http_status": int(blocked[0])}
    return {**result, "reason": "exact-original reopen and final result do not agree"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("transcript", type=Path)
    parser.add_argument("command_exit", type=int)
    args = parser.parse_args()
    evidence = evaluate(args.transcript.read_text(encoding="utf-8", errors="replace"), args.command_exit)
    print(json.dumps(evidence, sort_keys=True))
    return 0 if evidence["state"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
