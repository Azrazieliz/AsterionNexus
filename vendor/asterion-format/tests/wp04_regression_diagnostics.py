"""WP04 diagnostics only: never convert unavailable acquisition into a pass.

The pytest process retains its normal nonzero exit status for all failures.
The independent inventory records actual exception codes and execution stages,
so missing original evidence is not confused with an implementation defect.
"""
import json
import os
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

RESULTS = Path("wp04-results")


def pytest_runtest_logreport(report):
    # The hook below attaches the actual exception code before serialization.
    RESULTS.mkdir(exist_ok=True)
    row = {"nodeid": report.nodeid, "stage": report.when,
           "outcome": report.outcome, "duration": report.duration,
           "faultCode": dict(report.user_properties).get("wp04_fault_code"),
           "detail": str(report.longrepr)[:1200] if report.failed else None}
    with (RESULTS / "python-events.jsonl").open("a", encoding="utf-8") as output:
        output.write(json.dumps(row, ensure_ascii=False) + "\n")


def pytest_configure(config):
    # Import pytest only inside its plugin entry point; the standalone summary
    # still works even if dependency installation failed before pytest existed.
    import pytest
    from asterion.owned.contracts import OwnedFault

    class FaultCapture:
        @pytest.hookimpl(hookwrapper=True)
        def pytest_runtest_makereport(self, item, call):
            outcome = yield
            report = outcome.get_result()
            if call.excinfo is not None and isinstance(call.excinfo.value, OwnedFault):
                report.user_properties.append(("wp04_fault_code", call.excinfo.value.code))

    config.pluginmanager.register(FaultCapture(), "wp04-actual-fault-code")


def summarize(root):
    summary = {"schema": "asterion.wp04.executed-regression/1",
               "commit": os.environ.get("GITHUB_SHA"), "workflowRun": os.environ.get("GITHUB_RUN_ID"),
               "native": {"state": "not-executed"},
               "nativeKnowledge": {"state": "not-executed"},
               "python": {"state": "not-executed"}}
    native = root / "native-regression.log"
    if native.exists():
        text = native.read_text(errors="replace")
        match = re.search(r"test result: (ok|FAILED)\. (\d+) passed; (\d+) failed; (\d+) ignored; (\d+) measured; (\d+) filtered out", text)
        summary["native"] = {"state": "incomplete"} if not match else dict(
            state=match[1], passed=int(match[2]), failed=int(match[3]),
            ignored=int(match[4]), measured=int(match[5]), filtered=int(match[6]))
        summary["native"]["failedTests"] = re.findall(r"^test (.+?) \.\.\. FAILED\s*$", text, re.M)
    knowledge = root / "native-knowledge.log"
    if knowledge.exists():
        text = knowledge.read_text(errors="replace")
        count = re.search(r"Ran (\d+) tests?", text)
        status = re.search(r"^FAILED \(([^)]+)\)$|^OK(?: \(([^)]+)\))?$", text, re.M)
        summary["nativeKnowledge"] = {"state": "incomplete"} if not count or not status else {
            "state": "failed" if status[1] else "passed", "executed": int(count[1]),
            "detail": status[1] or status[2]}
    xml = root / "wp04-regression.xml"
    events = root / "python-events.jsonl"
    if xml.exists() and events.exists():
        records = [json.loads(row) for row in events.read_text().splitlines() if row]
        suites = list(ET.parse(xml).getroot().iter("testsuite"))
        counts = {key: sum(int(s.get(key, 0)) for s in suites)
                  for key in ("tests", "failures", "errors", "skipped")}
        blocked = sorted({row["nodeid"] for row in records if row["stage"] == "call"
                          and row["outcome"] == "failed"
                          and row["faultCode"] == "unacquired_acceptance_case"})
        failures = [row for row in records if row["outcome"] == "failed" and
                    not (row["stage"] == "call" and row["faultCode"] == "unacquired_acceptance_case")]
        summary["python"] = {"state": "failed" if counts["failures"] or counts["errors"] else "passed",
            **counts, "unacquiredEmpiricalCases": blocked, "otherFailedStages": failures}
    (root / "summary.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n")
    print("### WP04 executed regression diagnostics")
    for key in ("native", "nativeKnowledge", "python"):
        detail = {k:v for k,v in summary[key].items() if k not in ("unacquiredEmpiricalCases", "otherFailedStages", "failedTests")}
        print(f"- {key}: `{json.dumps(detail, sort_keys=True)}`")
    py = summary["python"]
    if "unacquiredEmpiricalCases" in py:
        print(f"- Unacquired empirical cases (still failed): {len(py['unacquiredEmpiricalCases'])}")
        print(f"- Other failed execution stages: {len(py['otherFailedStages'])}")
    print("See summary.json and retained test logs. No unavailable or unexecuted obligation is a pass.")


if __name__ == "__main__":
    summarize(Path(sys.argv[1]))
