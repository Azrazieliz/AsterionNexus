#!/usr/bin/env python3
"""Owner-only PRE-ACCEPTANCE Nexus test delivery.

Explicit test artifact, not a fully certified release. Require exact-source
native and full-model gates, and independently establish that Android testing
passed all acquisition, legacy migration and video-export gates before the
single known glTF rendering assertion. Preserve the release signing identity,
artifact digest, package identity and native phone SHA readback unchanged.
Never install or alter donor applications/data.
"""
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.request

HEAD = os.environ["NEXUS_TEST_DELIVERY_SHA"]
assert re.fullmatch(r"[a-f0-9]{40}", HEAD), "Missing exact test source"
os.environ["NEXUS_DELIVERY_SHA"] = HEAD
checkout = Path(os.environ.get("NEXUS_OWNER_CHECKOUT", r"D:\AsterionNexusBuild\harmonization-6716f7a"))
release_source = subprocess.check_output(
    ["git", "-C", str(checkout), "show",
     HEAD + ":scripts/deliver_verified_nexus_owner_windows.py"], timeout=60)
module = {"__name__": "nexus_owner_release_functions"}
exec(compile(release_source, "nexus_owner_release_functions.py", "exec"), module)
auth = module["auth"]()
api = module["api"]
api_base = module["API"]
from urllib.request import urlopen
runs = api("/actions/runs?head_sha=" + HEAD + "&per_page=100", auth)["workflow_runs"]
by_name = {}
for run in sorted(runs, key=lambda a: a["id"], reverse=True):
    if run["head_sha"] == HEAD:
        by_name.setdefault(run["name"], run)
native_name, device_name, release_name = module["GATES"]
native = by_name[native_name]
device = by_name[device_name]
release = by_name[release_name]
assert native["status"] == "completed" and native["conclusion"] == "success", "Native regression gate incomplete"
assert release["status"] == "completed" and release["conclusion"] == "success", "Full model-inclusive release artifact unavailable"
assert device["status"] == "completed" and device["conclusion"] == "failure", "Test exception only for the known failed emulator renderer"
jobs = api("/actions/runs/" + str(device["id"]) + "/jobs?per_page=100", auth)["jobs"]
assert len(jobs) == 1, "Ambiguous Android acceptance job"
request = module["req"](api_base + "/actions/jobs/" + str(jobs[0]["id"]) + "/logs", auth)
# GitHub returns a short-lived signed Azure redirect. Never forward our
# GitHub Authorization header to that redirect: doing so conflicts with its
# SAS authentication and risks exporting credentials.
import urllib.error
from urllib.parse import urlparse
try:
    redirect = urllib.request.build_opener(module["NoRedirect"]).open(request, timeout=90)
    code, target = redirect.status, redirect.headers.get("Location")
    redirect.close()
except urllib.error.HTTPError as error:
    code, target = error.code, error.headers.get("Location")
assert code in (302, 307) and target, "Missing signed diagnostics redirect"
destination = urlparse(target)
assert destination.scheme == "https" and (
    (destination.hostname or "").endswith(".blob.core.windows.net") or
    (destination.hostname or "").endswith(".githubusercontent.com") or
    (destination.hostname or "").endswith(".actions.githubusercontent.com")
), "Untrusted diagnostics redirect"
with urlopen(target, timeout=120) as response:
    logs = response.read(10_000_000).decode("utf-8", errors="replace")
assert len(logs) < 10_000_000, "Android diagnostics truncated"
required = (
    "AST_SIM: NATIVE_OK ",
    "AST_SIM: NATIVE_206_OK ",
    "AST_SIM: NEXUS_ACQ_LIB_OK ",
    "AST_SIM: PARALLEL_NATIVE_OK ",
    "AST_SIM: PYTHON_RUNTIME_OK ",
    "AST_SIM: EMBEDDED_OK ",
    "AST_SIM: DONOR_MIGRATION_OK ",
    "AST_SIM: CORE_LEGACY_RECOVERY_OK ",
    "AST_SIM: MEDIA_EXPORT_OK ",
)
for marker in required:
    assert ("INSTRUMENTATION_STATUS: stream=" + marker) in logs, "Device proof missing: " + marker
failures = [line for line in logs.splitlines()
            if "INSTRUMENTATION_STATUS: stream=AST_SIM: FAIL " in line]
assert failures and all("IllegalStateException: Rendered texture missing:" in line for line in failures), (
    "Another Android gate failed; no test delivery")
assert "INSTRUMENTATION_RESULT: shortMsg=Process crashed." not in logs, "Native runtime crashed"
print("NEXUS_PREACCEPTANCE_SCOPE=" + json.dumps({
    "source": HEAD, "native_gate": native["id"], "release_gate": release["id"],
    "android_gate": device["id"], "verified_before_renderer": list(required),
    "known_failure": "glTF real texture pixels not verified",
    "classification": "OWNER_TEST_ONLY_NOT_COMPLETE_RELEASE"
}), flush=True)
module["ROOT"].mkdir(parents=True, exist_ok=True)
unsigned = module["obtain"](auth, release["id"])
signed = module["sign"](unsigned)
receipt = module["transfer"](signed)
receipt.update({
    "classification": "OWNER_TEST_ONLY_NOT_COMPLETE_RELEASE",
    "android_graphics_acceptance": False,
    "physical_installation_verified": False,
    "android_gate": device["id"],
    "native_gate": native["id"],
    "model_inclusive_gate": release["id"],
    "test_not_final_release": True,
})
(module["ROOT"] / "preacceptance-phone-transfer.json").write_text(
    json.dumps(receipt, indent=2), encoding="utf-8")
print("NEXUS_PREACCEPTANCE_PHONE_TRANSFER_VERIFIED=" + json.dumps(receipt), flush=True)
unsigned.unlink(missing_ok=True)
(module["ROOT"] / "candidate.zip").unlink(missing_ok=True)
